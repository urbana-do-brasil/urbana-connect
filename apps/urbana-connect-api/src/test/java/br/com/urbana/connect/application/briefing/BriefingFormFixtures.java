package br.com.urbana.connect.application.briefing;

import br.com.urbana.connect.domain.briefing.model.BriefingFormDefinition;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Synthetic answers that satisfy the enabled official form in API tests. */
final class BriefingFormFixtures {
    private static final BriefingFormCatalog FORMS = new BriefingFormCatalog();

    private BriefingFormFixtures() {
    }

    static Map<String, List<String>> requiredAnswers(String serviceType) {
        BriefingFormDefinition form = FORMS.formFor(serviceType).orElseThrow();
        Map<String, List<String>> answers = new LinkedHashMap<>();
        for (BriefingFormDefinition.Question question : form.allQuestions()) {
            if (!question.required() || question.isFileUpload()
                    || question.type() == BriefingFormDefinition.QuestionType.VIDEO_GUIDANCE) {
                continue;
            }
            answers.put(question.id(), question.options().isEmpty()
                    ? List.of("Resposta de teste")
                    : List.of(question.options().get(0).label()));
        }
        return Map.copyOf(answers);
    }

    static String requiredAnswersJson(ObjectMapper mapper, String serviceType) {
        try {
            return mapper.writeValueAsString(requiredAnswers(serviceType));
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException(failure);
        }
    }

    static String measurementQuestionId() {
        return "s5-q7";
    }
}
