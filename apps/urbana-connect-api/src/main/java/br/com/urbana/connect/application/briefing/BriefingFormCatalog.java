package br.com.urbana.connect.application.briefing;

import br.com.urbana.connect.domain.briefing.model.BriefingFormDefinition;
import br.com.urbana.connect.domain.briefing.model.BriefingFormDefinition.FileSpec;
import br.com.urbana.connect.domain.briefing.model.BriefingFormDefinition.Option;
import br.com.urbana.connect.domain.briefing.model.BriefingFormDefinition.Question;
import br.com.urbana.connect.domain.briefing.model.BriefingFormDefinition.QuestionType;
import br.com.urbana.connect.domain.briefing.model.BriefingFormDefinition.Section;
import br.com.urbana.connect.domain.briefing.model.BriefingFormDefinition.Theme;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Reads the four official Google Forms extractions shipped with the
 * application and exposes the MVP view of each ficha. The terms and fiscal
 * blocks are intentionally removed: they belong to checkout, not to the
 * briefing, per the CEO decision. Everything else preserves the original
 * order, options, instructions and conditional paths.
 */
public final class BriefingFormCatalog {
    private static final Map<String, String> FORM_KEYS = Map.of(
            "DECOR_INTERIORES", "decor-interiores",
            "DECOR_PINTURA", "decor-pintura",
            "DECOR_FACHADA", "decor-fachada",
            "DECOR_REFORMA", "decor-reforma");

    /** Fiscal sections are collected once at checkout, never in the briefing. */
    private static final Set<Integer> EXCLUDED_SECTIONS = Set.of(2, 4);
    private static final Set<String> EXCLUDED_QUESTIONS = Set.of("s1-q1");

    /**
     * Removing the PF/PJ gate would otherwise skip the non-fiscal profile
     * section (3). Keep that section in the same position the PF path used.
     */
    private static final Map<Integer, Integer> FORCED_NEXT = Map.of(1, 3);

    private final ObjectMapper objectMapper;
    private final Map<String, BriefingFormDefinition> forms;

    public BriefingFormCatalog() {
        this(new ObjectMapper());
    }

    public BriefingFormCatalog(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        Map<String, BriefingFormDefinition> loaded = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : FORM_KEYS.entrySet()) {
            loaded.put(entry.getKey(), load(entry.getKey(), entry.getValue()));
        }
        this.forms = Map.copyOf(loaded);
    }

    public Optional<BriefingFormDefinition> formFor(String serviceType) {
        if (serviceType == null || serviceType.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(forms.get(serviceType.trim().toUpperCase(Locale.ROOT)));
    }

    public Optional<String> formKeyFor(String serviceType) {
        return formFor(serviceType).map(BriefingFormDefinition::formKey);
    }

    private BriefingFormDefinition load(String serviceType, String formKey) {
        String location = "briefing-forms/" + formKey + "/formulario.json";
        byte[] bytes = read(location);
        try {
            JsonNode root = objectMapper.readTree(bytes);
            List<RawSection> raw = rawSections(root.path("secoes"));
            List<Section> sections = buildSections(raw, formKey);
            String version = formKey + "@" + sha256(bytes).substring(0, 12);
            JsonNode theme = root.path("tema");
            return new BriefingFormDefinition(serviceType, formKey, version,
                    root.path("titulo").asText("Decor"),
                    new Theme(theme.path("fonte").asText("League Spartan"),
                            theme.path("corDestaque").asText("#7e22ba"),
                            theme.path("corFundo").asText("#f2e9f8"),
                            asset(formKey, theme.path("capa").asText(""))),
                    sections);
        } catch (IOException failure) {
            throw new IllegalStateException("unable to read official briefing form " + location, failure);
        }
    }

    private List<RawSection> rawSections(JsonNode sectionsNode) {
        List<RawSection> raw = new ArrayList<>();
        if (!sectionsNode.isArray()) {
            throw new IllegalStateException("official briefing form has no sections array");
        }
        for (int index = 0; index < sectionsNode.size(); index++) {
            JsonNode section = sectionsNode.get(index);
            int number = index + 1;
            List<RawQuestion> questions = new ArrayList<>();
            JsonNode items = section.path("itens");
            for (int itemIndex = 0; itemIndex < items.size(); itemIndex++) {
                questions.add(rawQuestion(number, itemIndex + 1, items.get(itemIndex)));
            }
            raw.add(new RawSection(number, section.path("titulo").asText(""),
                    section.path("descricao").asText(""), questions,
                    optionalInt(section, "aposSecao")));
        }
        return List.copyOf(raw);
    }

    private RawQuestion rawQuestion(int section, int item, JsonNode node) {
        String id = "s" + section + "-q" + item;
        List<Option> options = new ArrayList<>();
        for (JsonNode option : node.path("opcoes")) {
            JsonNode dimensions = option.path("dimensoesExibicao");
            options.add(new Option(option.path("rotulo").asText(""),
                    option.path("imagem").asText(""),
                    dimensions.isArray() && dimensions.size() == 2 ? dimensions.get(0).asInt() : null,
                    dimensions.isArray() && dimensions.size() == 2 ? dimensions.get(1).asInt() : null,
                    optionalInt(option, "irParaSecao")));
        }
        FileSpec fileSpec = null;
        JsonNode attachments = node.path("anexos");
        if (!attachments.isMissingNode() && !attachments.isNull()) {
            List<String> types = new ArrayList<>();
            for (JsonNode type : attachments.path("tipos")) {
                types.add(type.asText(""));
            }
            fileSpec = new FileSpec(attachments.path("maximoArquivos").asInt(1),
                    attachments.path("maximoMBPorArquivo").asLong(1), types);
        }
        return new RawQuestion(id, item, type(node.path("tipo").asText("")),
                node.path("titulo").asText(""), node.path("descricao").asText(""),
                node.path("obrigatoria").asBoolean(false), options,
                textOrNull(node, "video"), fileSpec);
    }

    private List<Section> buildSections(List<RawSection> raw, String formKey) {
        Map<Integer, RawSection> byNumber = new LinkedHashMap<>();
        raw.forEach(section -> byNumber.put(section.number(), section));
        List<Section> sections = new ArrayList<>();
        for (RawSection section : raw) {
            if (EXCLUDED_SECTIONS.contains(section.number())) {
                continue;
            }
            List<Question> questions = new ArrayList<>();
            for (RawQuestion question : section.questions()) {
                if (EXCLUDED_QUESTIONS.contains(question.id())) {
                    continue;
                }
                String description = question.description();
                if (question.type() == QuestionType.FILE_UPLOAD && question.required()) {
                    description = (description == null || description.isBlank() ? "" : description + " ")
                            + "Envie fotos e um desenho simples com as medidas (pode ser feito à mão). "
                            + "O vídeo é opcional neste primeiro envio.";
                    if ("decor-reforma".equals(formKey)) {
                        description += " Inclua as tomadas e a localização dos interruptores no desenho.";
                    }
                    if ("decor-interiores".equals(formKey) || "decor-reforma".equals(formKey)) {
                        description += " Se for reaproveitar móveis, envie também as medidas e fotos deles.";
                    }
                }
                questions.add(new Question(question.id(), question.number(), question.type(),
                        question.label(), description, question.required(),
                        question.options().stream()
                                .map(option -> new Option(option.label(), asset(formKey, option.imagePath()),
                                        option.imageWidth(), option.imageHeight(),
                                        resolveTarget(byNumber, option.nextSection())))
                                .toList(),
                        question.videoUrl(), question.fileSpec()));
            }
            Integer forced = FORCED_NEXT.get(section.number());
            Integer next = forced != null
                    ? resolveTarget(byNumber, forced)
                    : resolveTarget(byNumber, effectiveNext(byNumber, section));
            sections.add(new Section(section.number(), section.title(), section.description(),
                    questions, next));
        }
        return List.copyOf(sections);
    }

    private static Integer effectiveNext(Map<Integer, RawSection> byNumber, RawSection section) {
        return section.skipToSection() != null ? section.skipToSection() : section.number() + 1;
    }

    /**
     * Follows the original skip chain until it lands on a section that the MVP
     * still presents. A missing target means the form ends.
     */
    private static Integer resolveTarget(Map<Integer, RawSection> byNumber, Integer target) {
        Integer current = target;
        Set<Integer> seen = new java.util.LinkedHashSet<>();
        while (current != null && current > 0 && current <= byNumber.size()
                && seen.add(current)) {
            if (!EXCLUDED_SECTIONS.contains(current)) {
                return current;
            }
            RawSection section = byNumber.get(current);
            current = section.skipToSection() != null ? section.skipToSection() : current + 1;
        }
        return null;
    }

    private static QuestionType type(String value) {
        return switch (value == null ? "" : value.toLowerCase(Locale.ROOT)) {
            case "resposta curta" -> QuestionType.SHORT_TEXT;
            case "parágrafo", "paragrafo" -> QuestionType.PARAGRAPH;
            case "escolha única", "escolha unica" -> QuestionType.SINGLE_CHOICE;
            case "caixas de seleção", "caixas de selecao" -> QuestionType.MULTIPLE_CHOICE;
            case "avaliação por estrelas", "avaliacao por estrelas" -> QuestionType.RATING;
            case "envio de arquivos" -> QuestionType.FILE_UPLOAD;
            case "vídeo de orientação", "video de orientacao" -> QuestionType.VIDEO_GUIDANCE;
            default -> throw new IllegalStateException("unsupported official question type: " + value);
        };
    }

    private static String asset(String formKey, String path) {
        if (path == null || path.isBlank()) {
            return null;
        }
        return "/briefing-assets/forms/" + formKey + "/" + path.substring(path.lastIndexOf('/') + 1);
    }

    private static Integer optionalInt(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asInt();
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() || value.asText().isBlank() ? null : value.asText();
    }

    private byte[] read(String location) {
        try (InputStream input = Thread.currentThread().getContextClassLoader()
                .getResourceAsStream(location)) {
            if (input == null) {
                throw new IllegalStateException("missing official briefing form resource: " + location);
            }
            return input.readAllBytes();
        } catch (IOException failure) {
            throw new IllegalStateException("unable to read official briefing form resource: " + location,
                    failure);
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception failure) {
            throw new IllegalStateException("unable to fingerprint official briefing form", failure);
        }
    }

    private record RawSection(int number, String title, String description,
                              List<RawQuestion> questions, Integer skipToSection) {
    }

    private record RawQuestion(String id, int number, QuestionType type, String label, String description,
                               boolean required, List<Option> options, String videoUrl,
                               FileSpec fileSpec) {
    }
}
