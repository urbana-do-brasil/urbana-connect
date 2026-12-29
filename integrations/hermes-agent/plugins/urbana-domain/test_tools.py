import json
import unittest
from io import BytesIO
from pathlib import Path
from urllib import error

import __init__ as plugin
from tools import SAFE_FAILURE, PluginClient, TOOL_NAMES, dispatch_tool


class FakeResponse:
    def __init__(self, body):
        self.body = body

    def __enter__(self):
        return self

    def __exit__(self, *_):
        return False

    def read(self):
        return json.dumps(self.body).encode("utf-8")


class PluginToolsTest(unittest.TestCase):
    def test_official_register_exposes_only_the_twelve_domain_tools(self):
        registered = []

        class Context:
            def register_tool(self, **kwargs):
                registered.append(kwargs)

        plugin.register(Context())

        self.assertEqual([item["name"] for item in registered], list(TOOL_NAMES))
        self.assertTrue(all(item["toolset"] == "urbana-domain" for item in registered))
        self.assertTrue(all(item["schema"]["parameters"]["additionalProperties"] is False
                            for item in registered))
        update_schema = next(item["schema"] for item in registered
                             if item["name"] == "update_customer_fact")
        self.assertEqual(update_schema["parameters"]["required"],
                         ["factType", "value", "evidence", "confidence"])
        self.assertIn("ENVIRONMENT", update_schema["parameters"]["properties"]["factType"]["enum"])

    def test_surface_contains_only_thirteen_domain_tools(self):
        self.assertEqual(len(TOOL_NAMES), 13)
        self.assertEqual(set(TOOL_NAMES), {
            "get_customer_profile", "update_customer_fact", "list_available_services",
            "prepare_terms", "collect_fiscal_data", "open_minor_consent", "prepare_payment",
            "get_open_order", "add_order_item", "change_order_item", "remove_order_item",
            "prepare_order_payment", "request_human_handoff",
        })

    def test_tool_descriptions_make_informative_service_lookup_distinct_from_commercial_actions(self):
        registered = []

        class Context:
            def register_tool(self, **kwargs):
                registered.append(kwargs)

        plugin.register(Context())
        descriptions = {item["name"]: item["description"] for item in registered}

        self.assertIn("como funciona", descriptions["list_available_services"].lower())
        self.assertIn("catálogo", descriptions["list_available_services"].lower())
        self.assertIn("intenção clara", descriptions["prepare_terms"].lower())
        self.assertIn("não use para dúvidas", descriptions["prepare_terms"].lower())
        self.assertIn("aceitos", descriptions["prepare_payment"].lower())
        self.assertIn("1 serviço por ambiente", descriptions["prepare_payment"].lower())
        self.assertIn("simulação", descriptions["prepare_payment"].lower())
        self.assertIn("nextaction", descriptions["prepare_payment"].lower())
        self.assertIn("confirmação é automática", descriptions["prepare_payment"].lower())
        self.assertIn("não peça comprovante", descriptions["prepare_payment"].lower())

    def test_prepare_payment_schema_enumerates_canonical_methods_with_natural_labels(self):
        registered = []

        class Context:
            def register_tool(self, **kwargs):
                registered.append(kwargs)

        plugin.register(Context())
        prepare_payment = next(item["schema"] for item in registered
                               if item["name"] == "prepare_payment")
        method = prepare_payment["parameters"]["properties"]["method"]

        self.assertEqual(method["enum"], ["PIX", "CARD"])
        self.assertIn("PIX", method["description"])
        self.assertIn("cartão de crédito", method["description"].lower())

    def test_order_schemas_are_business_only_and_require_a_number_to_change_or_remove(self):
        registered = []

        class Context:
            def register_tool(self, **kwargs):
                registered.append(kwargs)

        plugin.register(Context())
        add = next(item["schema"] for item in registered if item["name"] == "add_order_item")
        change = next(item["schema"] for item in registered if item["name"] == "change_order_item")
        remove = next(item["schema"] for item in registered if item["name"] == "remove_order_item")
        pay = next(item["schema"] for item in registered if item["name"] == "prepare_order_payment")

        self.assertEqual(add["parameters"]["required"], ["serviceType", "environment"])
        self.assertEqual(add["parameters"]["properties"]["orderIntent"]["enum"],
                         ["ADD_TO_OPEN_ORDER", "NEW_CONTRACT"])
        read = next(item["schema"] for item in registered if item["name"] == "get_open_order")
        self.assertIn("PAID", read["description"])
        self.assertIn("NEW_CONTRACT", read["description"])
        self.assertIn("ambígua", add["description"].lower())
        self.assertEqual(change["parameters"]["required"], ["itemNumber"])
        self.assertEqual(remove["parameters"]["required"], ["itemNumber"])
        self.assertEqual(pay["parameters"]["properties"]["method"]["enum"], ["PIX", "CARD"])
        self.assertTrue(all(item["schema"]["parameters"]["additionalProperties"] is False
                            for item in registered))

    def test_terms_leave_the_single_notice_offer_to_the_backend(self):
        terms = {"status": "PRESENTED", "url": "https://example.org/terms"}

        def opener(req, timeout):
            return FakeResponse({"ok": True, "result": terms})

        result = dispatch_tool("prepare_terms", {"serviceType": "DECOR_PINTURA"},
                               {"task_id": "session-1"}, PluginClient("http://internal", "token", opener))

        self.assertEqual(json.loads(result), {"ok": True, "result": terms})

    def test_order_dispatch_forwards_only_the_number_and_business_fields(self):
        requests = []

        def opener(req, timeout):
            requests.append(json.loads(req.data.decode("utf-8")))
            return FakeResponse({"ok": True, "result": {"status": "ITEM_CHANGED"}})

        result = dispatch_tool("change_order_item", {
            "itemNumber": 2,
            "environment": "varanda",
        }, {"task_id": "session-1"}, PluginClient("http://internal", "token", opener))

        self.assertEqual(json.loads(result)["ok"], True)
        self.assertEqual(requests[0]["arguments"], {"itemNumber": 2, "environment": "varanda"})
        self.assertNotIn("contactId", requests[0])

    def test_change_order_item_rejects_an_ambiguous_call_without_a_change(self):
        result = dispatch_tool("change_order_item", {"itemNumber": 1},
                               {"task_id": "session-1"}, None)

        self.assertFalse(json.loads(result)["ok"])

    def test_add_order_item_forwards_valid_order_intent_and_rejects_unknown_value(self):
        requests = []

        def opener(req, timeout):
            requests.append(json.loads(req.data.decode("utf-8")))
            return FakeResponse({"ok": True, "result": {"status": "ITEM_ADDED", "newPurchase": True}})

        result = dispatch_tool("add_order_item", {
            "serviceType": "Decor Pintura",
            "environment": "quarto",
            "orderIntent": "NEW_CONTRACT",
        }, {"task_id": "session-1"}, PluginClient("http://internal", "token", opener))

        self.assertEqual(json.loads(result)["ok"], True)
        self.assertEqual(requests[0]["arguments"], {
            "serviceType": "Decor Pintura",
            "environment": "quarto",
            "orderIntent": "NEW_CONTRACT",
        })

        invalid = dispatch_tool("add_order_item", {
            "serviceType": "Decor Pintura",
            "environment": "quarto",
            "orderIntent": "OTHER",
        }, {"task_id": "session-1"}, None)
        self.assertFalse(json.loads(invalid)["ok"])

    def test_fiscal_schema_allows_only_the_payment_preference(self):
        registered = []

        class Context:
            def register_tool(self, **kwargs):
                registered.append(kwargs)

        plugin.register(Context())
        fiscal = next(item["schema"] for item in registered
                      if item["name"] == "collect_fiscal_data")

        self.assertEqual(fiscal["parameters"]["required"], [])
        self.assertEqual(fiscal["parameters"]["properties"]["paymentMethod"]["enum"], ["PIX", "CREDIT_CARD"])
        self.assertIn("link privado", fiscal["description"].lower())
        self.assertIn("não passam pelo modelo", fiscal["description"].lower())

    def test_private_delivery_descriptions_and_profile_leave_links_and_codes_to_backend(self):
        for name in ("open_minor_consent", "collect_fiscal_data"):
            with self.subTest(tool=name):
                description = plugin._schema(name)["description"].lower()
                self.assertIn("backend envia o link e o código em mensagens separadas", description)
                self.assertIn("não peça, envie ou repita", description)

        soul = (Path(__file__).resolve().parents[2] / "profile" / "SOUL.md").read_text()
        collapsed = " ".join(soul.lower().split())
        self.assertIn("o backend entrega o link e o código em mensagens separadas", collapsed)
        self.assertIn("não peça, envie ou repita links nem códigos desses formulários", collapsed)
        self.assertIn("só informe o envio quando a ferramenta confirmá-lo", collapsed)
        self.assertNotIn("envie ao responsável legal o link", collapsed)
        self.assertNotIn("envie o link, peça que a pessoa preencha", collapsed)

    def test_ficha_order_materials_and_optional_video_are_explicit_in_profile(self):
        soul = (Path(__file__).resolve().parents[2] / "profile" / "SOUL.md").read_text()
        collapsed = " ".join(soul.lower().split())
        self.assertIn("na primeira vez que usar a palavra “briefing”, explique", collapsed)
        self.assertIn("ficha do ambiente", collapsed)
        self.assertIn("perguntas iniciais da conversa", collapsed)
        self.assertIn("liberada somente depois da confirmação do pagamento integral", collapsed)
        order = [
            collapsed.index("pagamento integral"),
            collapsed.index("liberação e envio da ficha"),
            collapsed.index("revisão e aprovação da arquiteta"),
            collapsed.index("link para escolher o horário"),
        ]
        self.assertEqual(order, sorted(order))
        self.assertIn("materiais obrigatórios no primeiro envio", collapsed)
        self.assertIn("medidas e fotos dos móveis", collapsed)
        self.assertIn("tomadas e a localização dos interruptores", collapsed)
        self.assertIn("vista frontal da fachada ou do muro externo", collapsed)
        self.assertIn("o vídeo é opcional no primeiro envio nos quatro serviços", collapsed)
        self.assertIn("peça apenas esses itens, sem exigir tudo de novo", collapsed)
        self.assertIn("a ficha do ambiente (briefing) será liberada após o pagamento integral", collapsed)
        self.assertIn("reenviar o link da ficha do ambiente (briefing)", collapsed)

    def test_fiscal_dispatch_only_accepts_explicit_method(self):
        requests = []

        def opener(req, timeout):
            requests.append(json.loads(req.data.decode("utf-8")))
            return FakeResponse({"ok": True, "result": {"status": "PENDING"}})

        for arguments in ({"paymentMethod": "PIX"}, {"paymentMethod": "CREDIT_CARD"},
                          {"paymentMethod": "unknown"}, {"paymentMethod": "PIX", "taxId": "private"}):
            dispatch_tool("collect_fiscal_data", arguments, {"task_id": "session-1"},
                          PluginClient("http://internal", "token", opener))
        self.assertEqual([req["arguments"] for req in requests],
                         [{"paymentMethod": "PIX"}, {"paymentMethod": "CREDIT_CARD"}])

    def test_fiscal_dispatch_forwards_no_personal_data(self):
        requests = []

        def opener(req, timeout):
            requests.append(json.loads(req.data.decode("utf-8")))
            return FakeResponse({"ok": True, "result": {
                "status": "PENDING", "pageUrl": "https://connect.test/pagamento/dados-fiscais/token",
            }})

        result = dispatch_tool("collect_fiscal_data", {},
                               {"task_id": "session-1"},
                               PluginClient("http://internal", "token", opener))

        self.assertEqual(json.loads(result)["ok"], True)
        self.assertEqual(requests[0]["arguments"], {})
        self.assertNotIn("contactId", requests[0])
        self.assertNotIn("taxId", json.dumps(requests[0]))

    def test_soul_requires_progressive_replies_and_safe_payment_method_question(self):
        soul = (Path(__file__).resolve().parents[2] / "profile" / "SOUL.md").read_text()
        normalized = soul.lower()
        collapsed = " ".join(normalized.split())

        self.assertIn("responda somente à nova dúvida ou decisão", normalized)
        self.assertIn("não repita a lista completa", normalized)
        self.assertIn("pix ou cartão de crédito", normalized)
        self.assertIn("não chame `prepare_payment`", normalized)
        self.assertIn("não exponha ao cliente", normalized)
        self.assertIn("manual do espaço", collapsed)
        self.assertIn("tour virtual", collapsed)
        self.assertIn("suporte", collapsed)
        self.assertIn("antes de qualquer lista longa", collapsed)
        self.assertIn("o que resolve", collapsed)
        self.assertIn("sem “ler mais”", collapsed)
        self.assertIn("ficha do ambiente", collapsed)
        self.assertIn("liberada somente depois da confirmação do pagamento integral", collapsed)
        self.assertIn("vídeo é opcional no primeiro envio", collapsed)
        self.assertIn("apenas esses itens", collapsed)
        self.assertIn("parede e muro", collapsed)
        self.assertIn("não confirma reserva", collapsed)
        self.assertIn("não há data confirmada antes disso", collapsed)
        self.assertIn("sem esse dado, diga que ainda não há previsão", collapsed)
        self.assertIn("7 dias úteis são da produção", collapsed)
        self.assertIn("sem pagar novamente", collapsed)
        self.assertIn("projeto executivo é o desenho técnico detalhado", collapsed)
        self.assertIn("art/rrt é a responsabilidade técnica", collapsed)
        self.assertIn("apresente a lista completa somente se pedirem as entregas",
                      collapsed)
        self.assertIn("responda apenas esse ponto, sem listar todas as entregas nem o processo", collapsed)
        self.assertIn("uma pergunta de perfil por vez", collapsed)
        self.assertIn("confirmação é automática", collapsed)
        self.assertIn("não peça comprovante", collapsed)
        self.assertNotIn("depois de um preparo bem-sucedido, envie o link recebido e peça o comprovante",
                         collapsed)
        self.assertIn("no fluxo legado", collapsed)
        self.assertNotIn("await_payment_approval", normalized)
        self.assertNotIn("terms_not_accepted", normalized)


    def test_optional_profile_examples_and_skip_preserve_required_steps(self):
        text = (Path(__file__).resolve().parents[2] / "profile" / "SOUL.md").read_text()
        profile = text.split("## Perfil durante a contratação")[1].split("## ")[0]
        for question in ("Como prefere", "É sua primeira vez", "Com o que você trabalha"):
            with self.subTest(question=question):
                example = profile.split("`" + question, 1)[1].split("`", 1)[0]
                self.assertIn("opcional", example.lower())
                self.assertIn("pular perfil", example.lower())
        normalized = " ".join(text.lower().split())
        self.assertIn("recusa antecipada", normalized)
        self.assertIn("recusa só da ocupação", normalized)
        self.assertIn("preserve as respostas voluntárias", normalized)
        self.assertIn("pular o perfil não dispensa", normalized)
        self.assertIn("responsável legal", normalized)
        self.assertIn("depois das verificações obrigatórias, apresente os termos", normalized)
        self.assertIn("o sistema inclui a oferta de avisos", normalized)

    def test_offer_clarity_puts_price_limit_and_next_question_first_for_all_services(self):
        soul = (Path(__file__).resolve().parents[2] / "profile" / "SOUL.md").read_text()
        normalized = " ".join(soul.lower().split())
        self.assertIn("no primeiro parágrafo, antes de qualquer lista longa", normalized)
        self.assertIn("nunca deixe a pergunta depois de uma lista de entregas", normalized)
        house = normalized.split("na decor fachada", 1)[1].split("separe claramente", 1)[0]
        self.assertIn("preço é por ambiente/unidade contratada", house)
        self.assertIn("não o total automático da frente", house)
        self.assertIn("escopo claro", house)
        self.assertIn("2 × r$ 350 = r$ 700", house)
        self.assertIn("parede e muro fizerem parte da mesma frente", house)
        self.assertIn("não feche total nem prepare termos ou cobrança", house)
        self.assertIn("antes do pagamento", house)
        self.assertIn("sem exigir a ficha", house)
        reform = normalized.split("quando a dúvida for sobre o material da decor reforma", 1)[1]
        self.assertIn("responda logo na primeira frase", reform)
        self.assertIn("não garante projeto executivo de marcenaria", reform)
        self.assertIn("projeto executivo é o desenho técnico detalhado", reform)

    def test_deadline_profile_separates_wait_review_production_and_availability_cases(self):
        soul = (Path(__file__).resolve().parents[2] / "profile" / "SOUL.md").read_text()
        collapsed = " ".join(soul.lower().split())
        self.assertIn("na primeira resposta sobre prazo", collapsed)
        self.assertIn("quando a pessoa verá os horários", collapsed)
        self.assertIn("somente depois do pagamento e da aprovação da ficha", collapsed)
        self.assertIn("ainda não possui reserva", collapsed)
        self.assertIn("(1) **espera pela primeira reunião**", collapsed)
        self.assertIn("(2) **revisão dos materiais**", collapsed)
        self.assertIn("(3) **produção**", collapsed)
        self.assertIn("só começa depois da confirmação do pagamento integral", collapsed)
        self.assertIn("validação da ficha e dos materiais", collapsed)
        self.assertIn("realização da reunião online", collapsed)
        self.assertIn("pausam esse prazo", collapsed)
        self.assertIn("disponibilidade confiável retornada pela ferramenta ou pela agenda", collapsed)
        self.assertIn("fuso horário", collapsed)
        self.assertIn("não é reserva garantida", collapsed)
        self.assertIn("sem esse dado, diga que ainda não há previsão ou data confirmada", collapsed)
        self.assertIn("não há vagas", collapsed)
        self.assertIn("atendimento humano", collapsed)
        self.assertIn("sem pagar novamente", collapsed)

    def test_notice_offer_is_single_optional_and_independent_from_terms_acceptance(self):
        soul = (Path(__file__).resolve().parents[2] / "profile" / "SOUL.md").read_text()
        collapsed = " ".join(soul.lower().split())
        self.assertIn("o sistema inclui a oferta de avisos", collapsed)
        self.assertIn("não escreva nem repita essa pergunta", collapsed)
        self.assertIn("a escolha é opcional, em mensagem separada antes ou depois do aceite", collapsed)
        self.assertIn("não bloqueia a compra", collapsed)

    def test_prompt_instructions_cover_undefined_scope_and_disputed_terms(self):
        text = (Path(__file__).resolve().parents[2] / "profile" / "SOUL.md").read_text()
        normalized = " ".join(text.lower().split())
        self.assertIn("sem exigir a ficha", normalized)
        self.assertIn("com total indefinido, não prepare termos nem cobrança", normalized)
        self.assertIn("não presuma autorização de divulgação", normalized)
        self.assertIn("antes do aceite, use `request_human_handoff`", normalized)

    def test_service_detail_list_is_limited_to_deliverables_questions(self):
        description = plugin._schema("list_available_services")["description"].lower()
        self.assertIn("somente se pedirem as entregas",
                      description)
        self.assertIn("responda somente esse ponto, sem listar todas as entregas", description)

    def test_order_intent_clarification_requires_service_environment_and_intent_in_the_reply(self):
        soul = (Path(__file__).resolve().parents[2] / "profile" / "SOUL.md").read_text()
        collapsed = " ".join(soul.lower().split())
        self.assertIn("confirme o serviço, o ambiente e a intenção", collapsed)
        self.assertIn("incluir decor pintura para o quarto no pedido em aberto", collapsed)
        description = plugin._schema("add_order_item")["description"].lower()
        self.assertIn("confirme o serviço, o ambiente e a intenção", description)
        self.assertIn("incluir decor pintura para o quarto no pedido em aberto", description)

    def test_reissue_vocabulary_distinguishes_ficha_from_fiscal_payment_and_agenda(self):
        soul = (Path(__file__).resolve().parents[2] / "profile" / "SOUL.md").read_text()
        collapsed = " ".join(soul.lower().split())
        self.assertIn("inclusive dizendo “ficha”, “briefing” ou “questionário”", collapsed)
        self.assertIn("não trate a ficha fiscal nem o link de pagamento como esse reenvio", collapsed)
        self.assertIn("se a pessoa perguntar pela agenda, trate a pergunta como agendamento", collapsed)
        self.assertIn("sem oferecer o link da ficha", collapsed)
        self.assertIn("o backend reenvia o localizador da unidade liberada", collapsed)

    def test_paid_and_pending_order_guidance_preserves_previous_purchase_without_new_payment(self):
        soul = (Path(__file__).resolve().parents[2] / "profile" / "SOUL.md").read_text()
        collapsed = " ".join(soul.lower().split())
        self.assertIn("se `get_open_order` retornar `payment_pending`, não solicite nova cobrança", collapsed)
        self.assertIn("não encaminhe para atendimento humano só por haver uma compra paga", collapsed)
        self.assertIn("não sugira pagar novamente pelo pedido anterior", collapsed)
        description = plugin._schema("add_order_item")["description"].lower()
        self.assertIn("depois de um pedido pago, um novo item abre automaticamente um novo pedido",
                      description)
        self.assertIn("preservando o anterior", description)

    def test_handler_forwards_runtime_session_only(self):
        requests = []

        def opener(req, timeout):
            requests.append(json.loads(req.data.decode("utf-8")))
            return FakeResponse({"ok": True, "result": {"facts": []}})

        result = dispatch_tool("get_customer_profile", {},
                               {"task_id": "session-1", "principal": "test-principal"},
                               PluginClient("http://internal", "token", opener))
        self.assertEqual(json.loads(result)["ok"], True)
        self.assertEqual(requests[0]["sessionId"], "session-1")
        self.assertNotIn("contactId", requests[0])
        self.assertNotIn("turnId", requests[0])

    def test_handler_always_returns_json_and_rejects_model_identifiers(self):
        result = dispatch_tool("prepare_payment", {
            "serviceType": "DECOR", "method": "PIX", "contactId": "chosen-by-model",
        }, {"task_id": "session-1"}, None)
        payload = json.loads(result)
        self.assertFalse(payload["ok"])
        self.assertIsInstance(payload["error"], dict)
        self.assertEqual(payload["error"]["code"], "TEMPORARILY_UNAVAILABLE")

    def test_minor_consent_precedes_terms_in_both_checkout_flows(self):
        soul = (Path(__file__).resolve().parents[2] / "profile" / "SOUL.md").read_text()
        normalized = " ".join(soul.lower().split())
        self.assertIn("antes de chamar `prepare_order_payment` ou `prepare_terms`", normalized)
        self.assertIn("aguarde o aceite registrado do responsável antes de apresentar "
                      "os termos gerais ou gerar cobrança", normalized)

    def test_open_minor_consent_has_no_model_arguments_and_is_dispatchable(self):
        def opener(_req, timeout):
            return FakeResponse({"ok": True, "result": {"status": "PENDING"}})

        payload = json.loads(dispatch_tool(
            "open_minor_consent", {}, {"task_id": "session-1"},
            PluginClient("http://internal", "token", opener)))

        self.assertTrue(payload["ok"])
        self.assertEqual(payload["result"]["status"], "PENDING")

    def test_handler_catches_missing_runtime_session(self):
        payload = json.loads(dispatch_tool("list_available_services", {}, {}, None))
        self.assertFalse(payload["ok"])
        self.assertEqual(payload["error"]["nextAction"], "CORRECT_INPUT")

    def test_transports_structured_business_rejection_without_exception_text(self):
        def opener(_req, timeout):
            return FakeResponse({
                "ok": False,
                "error": {
                    "code": "TERMS_NOT_ACCEPTED",
                    "nextAction": "ASK_FOR_CLEAR_ACCEPTANCE",
                    "missingFields": [],
                    "customerMessage": "Antes do pagamento, preciso do seu aceite claro dos termos.",
                },
            })

        payload = json.loads(dispatch_tool(
            "prepare_payment", {"serviceType": "DECOR", "method": "PIX"},
            {"task_id": "session-1"}, PluginClient("http://internal", "token", opener)))

        self.assertFalse(payload["ok"])
        self.assertEqual(payload["error"]["code"], "TERMS_NOT_ACCEPTED")
        self.assertNotIn("exception", json.dumps(payload).lower())

    def test_transport_failure_never_exposes_forbidden_technical_vocabulary(self):
        def opener(_req, timeout):
            raise RuntimeError("HTTP 500 database API exception; retry with idempotency key")

        payload = json.loads(dispatch_tool(
            "get_customer_profile", {}, {"task_id": "session-1"},
            PluginClient("http://internal", "token", opener)))
        rendered = json.dumps(payload, ensure_ascii=False).lower()

        self.assertFalse(payload["ok"])
        for forbidden in ("http", "database", "api", "exception", "retry", "idempotency", "stack"):
            self.assertNotIn(forbidden, rendered)

    def test_http_business_rejection_keeps_the_structured_customer_safe_error(self):
        body = json.dumps({
            "ok": False,
            "error": {
                "code": "PAYMENT_METHOD_INVALID",
                "nextAction": "ASK_FOR_PAYMENT_METHOD",
                "missingFields": [],
                "customerMessage": "Para continuar, você prefere realizar o pagamento via PIX ou cartão de crédito?",
            },
        }).encode("utf-8")

        def opener(_req, timeout):
            raise error.HTTPError("http://internal", 409, "business rejection", {}, BytesIO(body))

        payload = json.loads(dispatch_tool(
            "prepare_payment", {"serviceType": "DECOR", "method": "link"},
            {"task_id": "session-1"}, PluginClient("http://internal", "token", opener)))

        self.assertFalse(payload["ok"])
        self.assertEqual(payload["error"], {
            "code": "PAYMENT_METHOD_INVALID",
            "nextAction": "ASK_FOR_PAYMENT_METHOD",
            "missingFields": [],
            "customerMessage": "Para continuar, você prefere realizar o pagamento via PIX ou cartão de crédito?",
        })

    def test_http_409_malformed_business_rejection_returns_generic_safe_failure(self):
        body = json.dumps({
            "ok": False,
            "error": {
                "code": "PAYMENT_METHOD_INVALID",
                "nextAction": "ASK_FOR_PAYMENT_METHOD",
                "missingFields": [],
            },
        }).encode("utf-8")

        def opener(_req, timeout):
            raise error.HTTPError("http://internal", 409, "malformed rejection", {}, BytesIO(body))

        payload = json.loads(dispatch_tool(
            "prepare_payment", {"serviceType": "DECOR", "method": "PIX"},
            {"task_id": "session-1"}, PluginClient("http://internal", "token", opener)))

        self.assertFalse(payload["ok"])
        self.assertEqual(payload["error"], SAFE_FAILURE)

    def test_http_409_technical_rejection_does_not_reach_hermes(self):
        body = json.dumps({
            "ok": False,
            "error": "database exception while committing payment",
            "trace": "java.lang.IllegalStateException: internal stack",
        }).encode("utf-8")

        def opener(_req, timeout):
            raise error.HTTPError("http://internal", 409, "technical conflict", {}, BytesIO(body))

        payload = json.loads(dispatch_tool(
            "prepare_payment", {"serviceType": "DECOR", "method": "PIX"},
            {"task_id": "session-1"}, PluginClient("http://internal", "token", opener)))
        rendered = json.dumps(payload, ensure_ascii=False).lower()

        self.assertFalse(payload["ok"])
        self.assertEqual(payload["error"], SAFE_FAILURE)
        for forbidden in ("database", "exception", "internal", "stack"):
            self.assertNotIn(forbidden, rendered)

    def test_http_500_technical_rejection_returns_generic_safe_failure(self):
        body = json.dumps({
            "ok": False,
            "error": {
                "code": "DATABASE_FAILURE",
                "nextAction": "RETRY",
                "missingFields": [],
                "customerMessage": "database connection exception",
            },
            "stack": "java.lang.RuntimeException: internal details",
        }).encode("utf-8")

        def opener(_req, timeout):
            raise error.HTTPError("http://internal", 500, "server failure", {}, BytesIO(body))

        payload = json.loads(dispatch_tool(
            "get_customer_profile", {}, {"task_id": "session-1"},
            PluginClient("http://internal", "token", opener)))
        rendered = json.dumps(payload, ensure_ascii=False).lower()

        self.assertFalse(payload["ok"])
        self.assertEqual(payload["error"], SAFE_FAILURE)
        for forbidden in ("database", "exception", "internal", "stack"):
            self.assertNotIn(forbidden, rendered)


if __name__ == "__main__":
    unittest.main()
