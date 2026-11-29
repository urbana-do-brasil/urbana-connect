package br.com.urbana.connect.domain.briefing.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Official briefing form for one service, reduced to the questions that the
 * MVP still asks after the terms and fiscal blocks moved to checkout. Section
 * and question ids follow the original document position so saved answers stay
 * readable even when a section is filtered out.
 */
public record BriefingFormDefinition(
        String serviceType,
        String formKey,
        String version,
        String title,
        Theme theme,
        List<Section> sections) {

    public BriefingFormDefinition {
        serviceType = require(serviceType, "serviceType");
        formKey = require(formKey, "formKey");
        version = require(version, "version");
        title = require(title, "title");
        theme = Objects.requireNonNull(theme, "theme");
        sections = sections == null ? List.of() : List.copyOf(sections);
        if (sections.isEmpty()) {
            throw new IllegalArgumentException("a briefing form needs at least one section");
        }
        Set<String> ids = new LinkedHashSet<>();
        for (Section section : sections) {
            for (Question question : section.questions()) {
                if (!ids.add(question.id())) {
                    throw new IllegalArgumentException("duplicate briefing question id: " + question.id());
                }
            }
        }
    }

    public enum QuestionType {
        SHORT_TEXT,
        PARAGRAPH,
        SINGLE_CHOICE,
        MULTIPLE_CHOICE,
        RATING,
        FILE_UPLOAD,
        VIDEO_GUIDANCE
    }

    public record Theme(String font, String accentColor, String backgroundColor, String coverPath) {
    }

    public record Section(int number, String title, String description,
                          List<Question> questions, Integer nextSection) {
        public Section {
            if (number < 1) {
                throw new IllegalArgumentException("section number must be positive");
            }
            title = require(title, "section title");
            questions = questions == null ? List.of() : List.copyOf(questions);
        }
    }

    public record Question(String id, int number, QuestionType type, String label, String description,
                           boolean required, List<Option> options, String videoUrl, FileSpec fileSpec) {
        public Question {
            id = require(id, "question id");
            type = Objects.requireNonNull(type, "type");
            label = require(label, "question label");
            options = options == null ? List.of() : List.copyOf(options);
            if ((type == QuestionType.SINGLE_CHOICE || type == QuestionType.MULTIPLE_CHOICE
                    || type == QuestionType.RATING) && options.isEmpty()) {
                throw new IllegalArgumentException("choice question without options: " + id);
            }
        }

        public boolean isChoice() {
            return type == QuestionType.SINGLE_CHOICE || type == QuestionType.MULTIPLE_CHOICE
                    || type == QuestionType.RATING;
        }

        public boolean isFileUpload() {
            return type == QuestionType.FILE_UPLOAD;
        }
    }

    public record Option(String label, String imagePath, Integer imageWidth, Integer imageHeight,
                         Integer nextSection) {
        public Option {
            label = require(label, "option label");
        }

        public Option(String label, String imagePath, Integer nextSection) {
            this(label, imagePath, null, null, nextSection);
        }
    }

    public record FileSpec(int maxFiles, long maxMegabytes, List<String> types) {
        public FileSpec {
            maxFiles = maxFiles <= 0 ? 1 : maxFiles;
            maxMegabytes = maxMegabytes <= 0 ? 1 : maxMegabytes;
            types = types == null ? List.of() : List.copyOf(types);
        }
    }

    /** Section numbers in the order this set of answers makes visible. */
    public List<Section> visibleSections(Map<String, List<String>> answers) {
        Map<String, List<String>> safe = answers == null ? Map.of() : answers;
        Map<Integer, Section> byNumber = new LinkedHashMap<>();
        sections.forEach(section -> byNumber.put(section.number(), section));
        List<Section> visible = new ArrayList<>();
        Set<Integer> visited = new LinkedHashSet<>();
        Integer current = sections.get(0).number();
        while (current != null && byNumber.containsKey(current) && visited.add(current)) {
            Section section = byNumber.get(current);
            visible.add(section);
            Integer route = routeAfter(section, safe);
            current = route != null ? route : section.nextSection();
        }
        return List.copyOf(visible);
    }

    public List<Question> visibleQuestions(Map<String, List<String>> answers) {
        return visibleSections(answers).stream()
                .flatMap(section -> section.questions().stream())
                .toList();
    }

    public List<Question> allQuestions() {
        return sections.stream().flatMap(section -> section.questions().stream()).toList();
    }

    public Map<String, Question> questionsById() {
        Map<String, Question> byId = new LinkedHashMap<>();
        allQuestions().forEach(question -> byId.put(question.id(), question));
        return Map.copyOf(byId);
    }

    /**
     * Normalizes and validates answers against the current form. A blank
     * answer removes the key. The caller maps the failure to the public error
     * vocabulary; no persisted value is ever rewritten silently.
     */
    public Map<String, List<String>> normalizeAnswers(Map<String, List<String>> answers) {
        if (answers == null || answers.isEmpty()) {
            return Map.of();
        }
        Map<String, Question> byId = questionsById();
        Map<String, List<String>> normalized = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : answers.entrySet()) {
            String id = entry.getKey();
            Question question = byId.get(id);
            if (question == null) {
                throw new IllegalArgumentException("unknown briefing question: " + id);
            }
            List<String> values = entry.getValue();
            if (values == null || values.isEmpty()) {
                continue;
            }
            switch (question.type()) {
                case SHORT_TEXT, PARAGRAPH -> normalized.put(id, List.of(text(values.get(0), id)));
                case SINGLE_CHOICE, RATING -> normalized.put(id,
                        List.of(option(question, values.get(0), false)));
                case MULTIPLE_CHOICE -> {
                    Set<String> selected = new LinkedHashSet<>();
                    for (String value : values) {
                        if (value != null && !value.isBlank()) {
                            selected.add(option(question, value, true));
                        }
                    }
                    if (!selected.isEmpty()) {
                        normalized.put(id, List.copyOf(selected));
                    }
                }
                case FILE_UPLOAD -> throw new IllegalArgumentException(
                        "file questions must be answered with an attachment: " + id);
                case VIDEO_GUIDANCE -> throw new IllegalArgumentException(
                        "guidance is not an answerable question: " + id);
            }
        }
        return Map.copyOf(normalized);
    }

    /**
     * Missing material for an explicit submission. Codes keep the existing
     * service-level vocabulary and add one {@code QUESTION:<id>} entry per
     * empty required answer so the page can point at the right card.
     */
    public List<String> missingRequiredAnswers(Map<String, List<String>> answers,
                                               List<BriefingAttachment> attachments) {
        Map<String, List<String>> safeAnswers = answers == null ? Map.of() : answers;
        List<BriefingAttachment> safeAttachments = attachments == null ? List.of() : attachments;
        List<String> missing = new ArrayList<>();
        for (Question question : visibleQuestions(safeAnswers)) {
            if (!question.required() || question.type() == QuestionType.VIDEO_GUIDANCE) {
                continue;
            }
            if (question.isFileUpload()) {
                boolean present = safeAttachments.stream()
                        .anyMatch(file -> question.id().equals(file.questionId()));
                if (!present) {
                    missing.add("QUESTION:" + question.id());
                }
                continue;
            }
            List<String> value = safeAnswers.get(question.id());
            if (value == null || value.stream().allMatch(item -> item == null || item.isBlank())) {
                missing.add("QUESTION:" + question.id());
            }
        }
        return List.copyOf(missing);
    }

    public Question question(String id) {
        return questionsById().get(id);
    }

    private static Integer routeAfter(Section section, Map<String, List<String>> answers) {
        for (Question question : section.questions()) {
            if (question.type() != QuestionType.SINGLE_CHOICE) {
                continue;
            }
            List<String> selected = answers.get(question.id());
            if (selected == null || selected.isEmpty()) {
                continue;
            }
            String value = selected.get(0);
            for (Option option : question.options()) {
                if (option.label().equals(value) && option.nextSection() != null) {
                    return option.nextSection();
                }
            }
        }
        return null;
    }

    private static String text(String value, String id) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        if (trimmed.length() > 4000) {
            throw new IllegalArgumentException("answer exceeds the allowed length: " + id);
        }
        return trimmed;
    }

    private static String option(Question question, String value, boolean multiple) {
        String trimmed = value == null ? "" : value.trim();
        boolean known = question.options().stream().anyMatch(option -> option.label().equals(trimmed));
        if (!known) {
            throw new IllegalArgumentException("answer is not an option of " + question.id());
        }
        if (!multiple && question.type() == QuestionType.SINGLE_CHOICE && trimmed.isEmpty()) {
            throw new IllegalArgumentException("a single choice answer is required: " + question.id());
        }
        return trimmed;
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.trim();
    }
}
