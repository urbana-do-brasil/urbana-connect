package br.com.urbana.connect.domain.servicecatalog.model;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

public record ServiceCatalogItem(
        ServiceType type,
        String name,
        String emoji,
        String scenarioText,
        String presentationText,
        BigDecimal price,
        String termsResource,
        String paymentResource,
        String briefingResource,
        AreaRule areaRule,
        String scope,
        List<String> deliverables,
        List<String> process,
        List<String> responsibilities,
        List<String> exclusions,
        String support,
        boolean available) {

    private static final List<String> COMMON_DELIVERABLES = List.of(
            "Manual do Espaço em PDF",
            "Tour Virtual",
            "3 opções de solução",
            "2 rodadas de alterações ou ajustes");

    private static final List<String> COMMON_PROCESS_BEFORE_MATERIALS = List.of(
            "triagem e recomendação do serviço",
            "resumo e aceite dos termos item a item",
            "dados fiscais do pedido",
            "pagamento integral antecipado",
            "liberação da ficha do ambiente (briefing) somente após a confirmação do pagamento integral");

    private static final List<String> COMMON_PROCESS_AFTER_MATERIALS = List.of(
            "preenchimento e envio da ficha privada do ambiente com os materiais obrigatórios do serviço",
            "vídeo é opcional no primeiro envio; a arquiteta pode pedir na revisão",
            "revisão e validação dos materiais pela arquiteta",
            "correção apenas dos itens devolvidos pela arquiteta, quando houver",
            "agendamento pelo link de disponibilidade somente após a aprovação da ficha; o link não confirma reserva até a escolha no Google Agenda",
            "reunião online pelo Google Meet",
            "produção em até 7 dias úteis após pagamento integral confirmado, validação da ficha e dos materiais e realização da reunião online",
            "pausa do prazo enquanto o cliente estiver pendente de feedback ou aprovação",
            "aprovação final explícita",
            "entrega por e-mail do Manual do Espaço em PDF e do Tour Virtual",
            "suporte de 3 meses pelo WhatsApp");

    private static final List<String> COMMON_RESPONSIBILITIES = List.of(
            "Urba: triagem, termos, pagamento, ficha do ambiente (briefing) e orientações gerais.",
            "Arquiteta: validação, reunião, produção, opções, ajustes, Manual, Tour e exceções.",
            "Cliente: aceite, pagamento, ficha do ambiente (briefing), medidas, fotos, vídeo opcional no primeiro envio, materiais, profissionais e execução.");

    private static final List<String> COMMON_EXCLUSIONS = List.of(
            "A Urbana presta consultoria online e não executa obra ou pintura.",
            "A Urbana especifica, mas não compra materiais nem contrata profissionais.",
            "Estoque, preços, links de compra e disponibilidade de mobiliário não são garantidos.",
            "Uma terceira rodada de ajustes é exceção da arquiteta e não é prometida.",
            "O suporte não inclui visita, gestão de obra ou garantia do resultado.");

    /** Compatibility constructor for existing non-canonical adapters and tests. */
    public ServiceCatalogItem(ServiceType type,
                              String name,
                              String emoji,
                              String scenarioText,
                              String presentationText,
                              BigDecimal price,
                              String paymentLink,
                              String briefingLink,
                              boolean available) {
        this(type, name, emoji, scenarioText, presentationText, price, null, paymentLink, briefingLink,
                AreaRule.UNLIMITED_BY_CATALOG, scenarioText, List.of(), List.of(), List.of(), List.of(),
                "legacy adapter", available);
    }

    public ServiceCatalogItem {
        type = Objects.requireNonNull(type, "type");
        requireText(name, "name");
        requireText(emoji, "emoji");
        requireText(scenarioText, "scenarioText");
        requireText(presentationText, "presentationText");
        if (price == null || price.signum() < 0) {
            throw new IllegalArgumentException("price must be non-negative");
        }
        areaRule = Objects.requireNonNull(areaRule, "areaRule");
        requireText(scope, "scope");
        deliverables = immutableCopy(deliverables);
        process = immutableCopy(process);
        responsibilities = immutableCopy(responsibilities);
        exclusions = immutableCopy(exclusions);
        requireText(support, "support");
    }

    public String paymentLink() {
        return paymentResource;
    }

    public String briefingLink() {
        return briefingResource;
    }

    public String termsLink() {
        return termsResource;
    }

    public String description() {
        return scope;
    }

    public BigDecimal areaLimitSqm() {
        return areaRule.maximumSquareMeters();
    }

    public boolean isFixtureResource() {
        return isFixture(termsResource) && isFixture(paymentResource) && isFixture(briefingResource);
    }

    public static List<ServiceCatalogItem> approvedCatalog() {
        return canonicalCatalog();
    }

    public static List<ServiceCatalogItem> canonicalCatalog() {
        return List.of(
                service(
                        ServiceType.DECOR_INTERIORES,
                        "Decor Interiores",
                        "🛋️",
                        "Ambiente interno com layout, mobiliário, cores, materiais e composição; sem intervenção estrutural.",
                        new BigDecimal("400.00"),
                        AreaRule.UP_TO_20_SQM_PER_ENVIRONMENT,
                        "decor-interiores"),
                service(
                        ServiceType.DECOR_PINTURA,
                        "Decor Pintura",
                        "🎨",
                        "Pintura, desenhos e especificação de tintas; não inclui layout, mobiliário nem ensino prático de pintura.",
                        new BigDecimal("250.00"),
                        AreaRule.UNLIMITED_BY_CATALOG,
                        "decor-pintura"),
                service(
                        ServiceType.DECOR_FACHADA,
                        "Decor Fachada",
                        "🏡",
                        "Fachada, muro ou parede externa; pode considerar revestimentos, portão, iluminação e paisagismo conforme decisão da arquiteta. O preço é R$ 350 por ambiente/unidade contratada, não o total automático da frente. Fachada, muro e parede externa são unidades separadas. Confirme a quantidade e o total antes do aceite. Se houver dúvida de escopo sobre parede e muro da mesma frente, como definir se entram juntos ou em contratações separadas, a arquiteta avalia pelo WhatsApp antes do pagamento, sem exigir a ficha; não feche total, termos nem cobrança antes dessa avaliação.",
                        new BigDecimal("350.00"),
                        AreaRule.UNLIMITED_BY_CATALOG,
                        "decor-fachada"),
                service(
                        ServiceType.DECOR_REFORMA,
                        "Decor Reforma",
                        "🧱",
                        "Consultoria online para reforma de ambiente interno. Atende até 20 m² por ambiente contratado; mudanças técnicas dependem de avaliação da arquiteta e cada ambiente recebe sua própria solução. Inclui as soluções e o Manual do Espaço, mas não garante projeto executivo de marcenaria nem desenho técnico detalhado para fabricar os armários; se esse detalhamento for necessário, ele é contratado à parte com profissional habilitado.",
                        new BigDecimal("450.00"),
                        AreaRule.UP_TO_20_SQM_PER_ENVIRONMENT,
                        "decor-reforma"));
    }

    private static ServiceCatalogItem service(ServiceType type,
                                              String name,
                                              String emoji,
                                              String scope,
                                              BigDecimal price,
                                              AreaRule areaRule,
                                              String resourceKey) {
        String area = areaRule.description();
        String presentation = scope + " Área: " + area + ".";
        String fixtureBase = "https://fixtures.urbana.local/";
        return new ServiceCatalogItem(
                type,
                name,
                emoji,
                scope,
                presentation,
                price,
                fixtureBase + "terms/" + resourceKey,
                fixtureBase + "payment/" + resourceKey,
                fixtureBase + "briefing/" + resourceKey,
                areaRule,
                scope,
                COMMON_DELIVERABLES,
                processFor(type),
                COMMON_RESPONSIBILITIES,
                exclusionsFor(type),
                "Suporte de 3 meses após a entrega pelo WhatsApp para dúvidas sobre o Manual e cores, sem visita e sem gestão de obra.",
                true);
    }

    private static List<String> processFor(ServiceType type) {
        return Stream.of(COMMON_PROCESS_BEFORE_MATERIALS, List.of(materialsFor(type)),
                        COMMON_PROCESS_AFTER_MATERIALS)
                .flatMap(List::stream)
                .toList();
    }

    static String materialsFor(ServiceType type) {
        return switch (type) {
            case DECOR_INTERIORES -> "materiais obrigatórios no primeiro envio: fotos e um desenho simples, "
                    + "que pode ser feito à mão, com as medidas do espaço em vista superior; se quiser "
                    + "aproveitar móveis existentes, inclua também medidas e fotos desses móveis";
            case DECOR_PINTURA -> "materiais obrigatórios no primeiro envio: fotos e um desenho simples, "
                    + "que pode ser feito à mão, com as medidas do espaço em vista superior";
            case DECOR_FACHADA -> "materiais obrigatórios no primeiro envio: fotos e um desenho simples, "
                    + "que pode ser feito à mão, com as medidas da fachada ou do muro externo em vista frontal";
            case DECOR_REFORMA -> "materiais obrigatórios no primeiro envio: fotos e um desenho simples, "
                    + "que pode ser feito à mão, com as medidas do espaço, as tomadas e a localização dos "
                    + "interruptores; se quiser aproveitar móveis existentes, inclua também medidas e fotos desses móveis";
            case DECOR -> throw new IllegalArgumentException(
                    "DECOR is a legacy alias and is not part of the canonical catalog");
        };
    }

    private static List<String> exclusionsFor(ServiceType type) {
        if (type == ServiceType.DECOR_REFORMA) {
            return List.of(
                    "A Urbana presta consultoria online e não executa a obra.",
                    "A Urbana não compra materiais nem contrata profissionais.",
                    "Demandas estruturais, elétricas, hidráulicas, de gás, ART/RRT (responsabilidade técnica de engenharia ou arquitetura), projeto legal ou aprovações dependem de avaliação da arquiteta.",
                    "O suporte não inclui visita, gestão de obra ou garantia do resultado.");
        }
        return COMMON_EXCLUSIONS;
    }

    private static List<String> immutableCopy(List<String> values) {
        return values == null ? List.of() : List.copyOf(values);
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    private static boolean isFixture(String resource) {
        return resource != null && resource.startsWith("https://fixtures.urbana.local/");
    }
}
