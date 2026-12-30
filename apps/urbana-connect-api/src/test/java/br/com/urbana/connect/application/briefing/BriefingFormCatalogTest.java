package br.com.urbana.connect.application.briefing;

import br.com.urbana.connect.domain.briefing.model.BriefingFormDefinition;
import br.com.urbana.connect.domain.briefing.model.BriefingFormDefinition.Question;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BriefingFormCatalogTest {
    private final BriefingFormCatalog catalog = new BriefingFormCatalog();

    @Test
    void readsTheOfficialInterioresFormWithoutTheCheckoutOnlyFiscalBlocks() {
        BriefingFormDefinition form = catalog.formFor("DECOR_INTERIORES").orElseThrow();

        assertThat(form.formKey()).isEqualTo("decor-interiores");
        assertThat(form.version()).startsWith("decor-interiores@");
        assertThat(form.sections()).extracting(BriefingFormDefinition.Section::number)
                .containsExactly(1, 3, 5, 6, 7, 8, 9, 10, 11);
        assertThat(form.visibleQuestions(Map.of())).hasSize(28);
        assertThat(form.visibleQuestions(Map.of()).stream().filter(Question::required)).hasSize(25);
        assertThat(form.visibleQuestions(Map.of()).stream().filter(question -> !question.required()))
                .hasSize(3);
        assertThat(form.visibleQuestions(Map.of()))
                .noneMatch(question -> question.id().startsWith("s2-")
                        || question.id().startsWith("s4-")
                        || question.id().equals("s1-q1"));
        assertThat(form.visibleQuestions(Map.of()).stream()
                .flatMap(question -> question.options().stream())
                .filter(option -> option.imagePath() != null))
                .hasSize(82);
        assertThat(form.visibleQuestions(Map.of()))
                .anySatisfy(question -> {
                    assertThat(question.id()).isEqualTo("s5-q6");
                    assertThat(question.type()).isEqualTo(BriefingFormDefinition.QuestionType.VIDEO_GUIDANCE);
                    assertThat(question.videoUrl()).isEqualTo("https://youtu.be/XYjfZPQwnbw");
                });
        assertThat(form.visibleQuestions(Map.of()))
                .anySatisfy(question -> {
                    assertThat(question.id()).isEqualTo("s5-q7");
                    assertThat(question.type()).isEqualTo(BriefingFormDefinition.QuestionType.FILE_UPLOAD);
                    assertThat(question.required()).isTrue();
                    assertThat(question.fileSpec().maxFiles()).isEqualTo(10);
                });
        assertThat(form.visibleQuestions(Map.of()).get(0).label())
                .isEqualTo("O serviço é para Pessoa Física ou Jurídica?");
    }

    @Test
    void keepsTheNonFiscalConditionalPathsOfTheOtherOfficialForms() {
        BriefingFormDefinition fachada = catalog.formFor("DECOR_FACHADA").orElseThrow();
        assertThat(fachada.visibleSections(Map.of())).extracting(BriefingFormDefinition.Section::number)
                .containsExactly(1, 3, 5, 6, 7, 9, 10);

        Question finish = fachada.question("s6-q4");
        assertThat(finish.label()).isEqualTo("Você deseja aplicar revestimento ou pintura?");
        assertThat(finish.options()).extracting(BriefingFormDefinition.Option::nextSection)
                .containsExactly(8, 7);

        assertThat(fachada.visibleSections(Map.of(finish.id(),
                List.of("Revestimento (Alta durabilidade e custo) 💰💰"))))
                .extracting(BriefingFormDefinition.Section::number)
                .containsExactly(1, 3, 5, 6, 8, 9, 10);
        assertThat(fachada.visibleSections(Map.of(finish.id(),
                List.of("Pintura (Versátil e durável) 💰"))))
                .extracting(BriefingFormDefinition.Section::number)
                .containsExactly(1, 3, 5, 6, 7, 9, 10);

        assertThat(catalog.formFor("DECOR_PINTURA")).isPresent();
        assertThat(catalog.formFor("DECOR_REFORMA")).isPresent();
        assertThat(catalog.formFor("UNKNOWN")).isEmpty();
    }

    @Test
    void loadsAllFourApprovedFormsAndTheirCopiedImages() {
        for (String service : List.of("DECOR_INTERIORES", "DECOR_PINTURA", "DECOR_FACHADA", "DECOR_REFORMA")) {
            BriefingFormDefinition form = catalog.formFor(service).orElseThrow();
            assertThat(form.sections()).isNotEmpty();
            assertThat(getClass().getResource("/static" + form.theme().coverPath())).isNotNull();
            assertThat(form.visibleQuestions(Map.of()).stream()
                    .flatMap(question -> question.options().stream())
                    .map(BriefingFormDefinition.Option::imagePath)
                    .filter(java.util.Objects::nonNull))
                    .allSatisfy(path -> assertThat(getClass().getResource("/static" + path)).isNotNull());
        }
    }

    @Test
    void routesTheRestoredPersonTypeQuestionWithoutBringingFiscalBlocks() {
        BriefingFormDefinition form = catalog.formFor("DECOR_INTERIORES").orElseThrow();
        BriefingFormDefinition.Question person = form.question("s1-q2");
        assertThat(person.label()).isEqualTo("O serviço é para Pessoa Física ou Jurídica?");
        assertThat(person.options()).extracting(BriefingFormDefinition.Option::nextSection)
                .containsExactly(3, 5);
        assertThat(form.visibleSections(Map.of(person.id(), List.of("Pessoa Física"))))
                .extracting(BriefingFormDefinition.Section::number).contains(3).doesNotContain(2, 4);
        assertThat(form.visibleSections(Map.of(person.id(), List.of("Pessoa Jurídica"))))
                .extracting(BriefingFormDefinition.Section::number).doesNotContain(2, 3, 4);
    }

    @Test
    void addsTheApprovedDrawingAndReformaInstructionsToTheRequiredUpload() {
        for (String service : List.of("DECOR_INTERIORES", "DECOR_PINTURA", "DECOR_FACHADA", "DECOR_REFORMA")) {
            BriefingFormDefinition form = catalog.formFor(service).orElseThrow();
            assertThat(form.visibleQuestions(Map.of()).stream()
                    .filter(question -> question.type() == BriefingFormDefinition.QuestionType.FILE_UPLOAD)
                    .filter(BriefingFormDefinition.Question::required)
                    .map(BriefingFormDefinition.Question::description))
                    .anySatisfy(description -> assertThat(description)
                            .contains("desenho simples")
                            .contains("O vídeo é opcional neste primeiro envio."));
        }
        assertThat(catalog.formFor("DECOR_REFORMA").orElseThrow().visibleQuestions(Map.of()).stream()
                .filter(question -> question.type() == BriefingFormDefinition.QuestionType.FILE_UPLOAD)
                .filter(BriefingFormDefinition.Question::required)
                .map(BriefingFormDefinition.Question::description))
                .anySatisfy(description -> assertThat(description).contains("tomadas", "interruptores"));
        assertThat(catalog.formFor("DECOR_INTERIORES").orElseThrow().visibleQuestions(Map.of()).stream()
                .filter(question -> question.type() == BriefingFormDefinition.QuestionType.FILE_UPLOAD)
                .filter(BriefingFormDefinition.Question::required)
                .map(BriefingFormDefinition.Question::description))
                .anySatisfy(description -> assertThat(description).contains("reaproveitar móveis"));
    }

    @Test
    void validatesAnswersAgainstTheOfficialQuestionsAndOptions() {
        BriefingFormDefinition form = catalog.formFor("DECOR_INTERIORES").orElseThrow();

        assertThat(form.normalizeAnswers(Map.of(
                "s3-q1", List.of("  Ela / Dela (Feminino)  "),
                "s6-q1", List.of("Clássico", "Moderno", "Clássico"))))
                .containsEntry("s3-q1", List.of("Ela / Dela (Feminino)"))
                .containsEntry("s6-q1", List.of("Clássico", "Moderno"));

        assertThatThrownBy(() -> form.normalizeAnswers(Map.of("s9-q1", List.of("Inexistente"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not an option");
        assertThatThrownBy(() -> form.normalizeAnswers(Map.of("s99-q1", List.of("x"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unknown briefing question");
        assertThatThrownBy(() -> form.normalizeAnswers(Map.of("s5-q7", List.of("arquivo.pdf"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("attachment");
    }

    @Test
    void reportsEachMissingRequiredAnswerWithItsStableId() {
        BriefingFormDefinition form = catalog.formFor("DECOR_INTERIORES").orElseThrow();

        List<String> missing = form.missingRequiredAnswers(Map.of(), List.of());

        assertThat(missing).contains("QUESTION:s1-q2", "QUESTION:s3-q1", "QUESTION:s5-q1",
                "QUESTION:s5-q7", "QUESTION:s11-q1");
        assertThat(missing).hasSize(25);
    }
}
