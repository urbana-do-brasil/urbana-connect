"""Restricted Urbana domain plugin for the isolated Hermes POC.

Hermes v2026.8.3 discovers directory plugins through ``register(ctx)``.  The
plugin does not expose a generic HTTP or shell tool: every handler validates
business-only arguments and derives the session identity from Hermes' runtime.
"""

try:
    from .tools import TOOL_NAMES, dispatch_tool
except ImportError:  # direct local unittest import
    from tools import TOOL_NAMES, dispatch_tool

TOOLSET = "urbana-domain"

TOOL_DESCRIPTIONS = {
    "get_customer_profile": (
        "Consulta o perfil e os fatos já confirmados do cliente para manter contexto. "
        "Não use para inventar ou inferir dados ausentes."
    ),
    "update_customer_fact": (
        "Registra um fato que o cliente acabou de informar, usando somente os tipos permitidos."
    ),
    "list_available_services": (
        "Consulta o catálogo aprovado de serviços. Use quando o cliente perguntar como funciona, "
        "o que recebe, etapas, escopo, limites, disponibilidade ou preço. O resultado contém o "
        "catálogo rico; responda à dúvida sem iniciar termos, pagamento ou handoff por esse motivo. "
        "Ao recomendar, comece pelo que resolve, preço por ambiente e condição decisiva, com uma "
        "pergunta curta; deixe a lista completa de entregas sob demanda e evite respostas longas "
        "que escondem informações atrás de “Ler mais”. Explique como funciona a consultoria "
        "online em até três frases curtas. Somente se pedirem as entregas, detalhe "
        "Manual do Espaço em PDF, Tour Virtual, 3 opções, até 2 rodadas "
        "de ajustes e suporte; para uma dúvida sobre um detalhe específico, responda somente esse "
        "ponto, sem listar todas as entregas. Use os materiais obrigatórios e opcionais e a ordem "
        "pagamento → ficha → revisão → agenda → produção retornados pelo catálogo."
    ),
    "prepare_terms": (
        "Prepara os termos de um serviço já escolhido para uma intenção clara de contratação. "
        "Use somente nesse momento; não use para dúvidas, explicações ou comparação de serviços. "
        "Peça apenas o aceite. A pergunta sobre avisos é acrescentada pelo sistema."
    ),
    "collect_fiscal_data": (
        "Abre um link privado para o cliente preencher os dados fiscais do pedido. Use depois "
        "dos aceites aplicáveis e antes de gerar Pix ou link de cartão. Informe paymentMethod "
        "apenas com a escolha explícita do cliente (PIX ou CREDIT_CARD). O backend envia o link "
        "e o código em mensagens separadas. Não peça, envie ou repita o link ou o código; só "
        "informe o envio se a ferramenta confirmar. Aguarde a confirmação do preenchimento. "
        "Não peça CPF, CNPJ, e-mail ou endereço no chat: esses dados não passam pelo modelo. "
        "O mesmo tomador vale para a cobrança conjunta. Não prometa emissão automática de nota fiscal."
    ),
    "get_open_order": (
        "Consulta o último pedido da conversa com a lista numerada de serviço, ambiente, "
        "preço e total. Use sempre que a pessoa pedir o resumo ou antes de alterar um item. "
        "PAID indica pedido quitado. Para nova compra explícita use add_order_item com NEW_CONTRACT. "
        "Em PAYMENT_PENDING não solicite novo pagamento. Não invente itens, números ou preços."
    ),
    "add_order_item": (
        "Adiciona um par serviço/ambiente ao pedido em aberto e devolve a lista numerada "
        "atualizada. Use somente quando a pessoa disser claramente o serviço e o ambiente. "
        "Se já houver pedido em aberto e a intenção de incluir nele ou contratar separadamente "
        "for ambígua, pergunte antes de chamar, pedindo na mesma pergunta que a pessoa confirme "
        "o serviço, o ambiente e a intenção (por exemplo, 'incluir Decor Pintura para o quarto "
        "no pedido em aberto'). Use orderIntent='ADD_TO_OPEN_ORDER' para incluir no pedido em "
        "aberto ou orderIntent='NEW_CONTRACT' quando a pessoa pedir uma contratação separada. "
        "Depois de um pedido pago, um novo item abre automaticamente um novo pedido, "
        "preservando o anterior. Toda mudança de composição invalida os aceites anteriores; "
        "não prometa pagamento antes de novo aceite por item."
    ),
    "change_order_item": (
        "Altera o serviço ou o ambiente de um item pelo número da lista. Se a pessoa não disser "
        "o número ou o que mudar, pergunte antes de chamar a ferramenta. A alteração gera novo "
        "resumo e invalida todos os aceites anteriores."
    ),
    "remove_order_item": (
        "Remove um item pelo número da lista e devolve o resumo atualizado. Se o número não "
        "existir ou não for informado, peça esclarecimento sem adivinhar."
    ),
    "prepare_order_payment": (
        "Prepara o pagamento do pedido em aberto depois que todos os itens tiverem aceite atual. "
        "Se faltar aceite, a ferramenta devolve o próximo item e o link dos termos; apresente "
        "somente esse item e peça o aceite. Quando houver dois ou mais itens, usa a cobrança "
        "conjunta discriminada; com um item, usa a cobrança de uma unidade. Aceita PIX ou CARD. "
        "Nunca chame sem a forma escolhida; pergunte PIX ou cartão de crédito primeiro. "
        "Depois do preparo, siga o nextAction e o paymentMode retornados."
    ),
    "open_minor_consent": (
        "Abre o termo de consentimento para o responsável legal quando o espaço é destinado a "
        "uma pessoa menor de idade. Use antes de apresentar os termos gerais. O backend envia o link "
        "e o código em mensagens separadas. Não peça, envie ou repita o link ou o código; só informe "
        "o envio se a ferramenta confirmar. Aguarde o aceite registrado antes dos termos gerais e da cobrança."
    ),
    "prepare_payment": (
        "Prepara o pagamento de um serviço somente depois de os termos terem sido apresentados "
        "e aceitos de forma textual clara, de os dados fiscais estarem registrados e de a pessoa "
        "escolher uma forma válida. "
        "As formas aceitas são PIX ou CARD (cartão de crédito). Se a forma não tiver sido "
        "informada, não use a ferramenta: pergunte se a pessoa prefere PIX ou cartão de crédito. "
        "Nunca use `link` como método; o link é a instrução retornada após o preparo. "
        "Depois do preparo, siga o `nextAction` e o `paymentMode` retornados: em "
        "`AWAIT_PAYMENT_CONFIRMATION`/`PROVIDER`, a confirmação é automática; não peça comprovante. "
        "Em `AWAIT_PAYMENT_PROOF`/`LEGACY_PROOF`, o fluxo legado pede comprovante; a POC usa uma "
        "simulação e não confirma que o player real permite escolher quantidade. "
        "Em ambos, oriente 1 serviço por ambiente. "
        "Não repita a chamada com os mesmos argumentos depois de uma rejeição: corrija a informação "
        "ou faça a pergunta necessária ao cliente."
    ),
    "request_human_handoff": (
        "Transfere para atendimento humano quando o cliente pedir uma pessoa explicitamente ou "
        "quando houver incapacidade real de avançar com as informações disponíveis."
    ),
}


def _schema(tool_name: str) -> dict:
    parameters = {"type": "object", "additionalProperties": False, "properties": {}}
    if tool_name in {"get_customer_profile", "list_available_services", "get_open_order"}:
        return _function_schema(tool_name, parameters)
    if tool_name == "update_customer_fact":
        parameters["properties"] = {
            "factType": {"type": "string", "enum": [
                "PRONOUN_PREFERENCE", "FIRST_TIME_HIRING", "OCCUPATION", "NEED", "SELECTED_SERVICE", "ENVIRONMENT"
            ]},
            "value": {},
            "evidence": {"type": "string"},
            "confidence": {"type": "string", "enum": ["CONFIRMED", "TENTATIVE"]},
        }
        parameters["required"] = ["factType", "value", "evidence", "confidence"]
    elif tool_name == "prepare_terms":
        parameters["properties"] = {"serviceType": {"type": "string"}}
        parameters["required"] = ["serviceType"]
    elif tool_name == "collect_fiscal_data":
        parameters["properties"] = {"paymentMethod": {"type": "string", "enum": ["PIX", "CREDIT_CARD"]}}
        parameters["required"] = []
    elif tool_name == "add_order_item":
        parameters["properties"] = {
            "serviceType": {"type": "string"},
            "environment": {"type": "string"},
            "orderIntent": {
                "type": "string",
                "enum": ["ADD_TO_OPEN_ORDER", "NEW_CONTRACT"],
                "description": "ADD_TO_OPEN_ORDER para incluir no pedido em aberto; NEW_CONTRACT para contratação separada.",
            },
        }
        parameters["required"] = ["serviceType", "environment"]
    elif tool_name == "change_order_item":
        parameters["properties"] = {
            "itemNumber": {"type": "integer", "minimum": 1},
            "serviceType": {"type": "string"},
            "environment": {"type": "string"},
        }
        parameters["required"] = ["itemNumber"]
    elif tool_name == "remove_order_item":
        parameters["properties"] = {
            "itemNumber": {"type": "integer", "minimum": 1},
        }
        parameters["required"] = ["itemNumber"]
    elif tool_name == "prepare_order_payment":
        parameters["properties"] = {
            "method": {
                "type": "string",
                "enum": ["PIX", "CARD"],
                "description": "Forma válida: PIX ou cartão de crédito.",
            },
        }
        parameters["required"] = ["method"]
    elif tool_name == "prepare_payment":
        parameters["properties"] = {
            "serviceType": {"type": "string"},
            "method": {
                "type": "string",
                "enum": ["PIX", "CARD"],
                "description": "Forma válida: PIX ou cartão de crédito.",
            },
        }
        parameters["required"] = ["serviceType", "method"]
    elif tool_name == "request_human_handoff":
        parameters["properties"] = {"reason": {"type": "string"}}
        parameters["required"] = ["reason"]
    return _function_schema(tool_name, parameters)


def _function_schema(tool_name: str, parameters: dict) -> dict:
    return {
        "name": tool_name,
        "description": TOOL_DESCRIPTIONS[tool_name],
        "parameters": parameters,
    }


def register(ctx) -> None:
    """Register the typed Urbana tools with Hermes' registry."""
    for name in TOOL_NAMES:
        def handler(arguments, _name=name, **runtime):
            return dispatch_tool(_name, arguments, runtime)

        ctx.register_tool(
            name=name,
            toolset=TOOLSET,
            schema=_schema(name),
            handler=handler,
            description=TOOL_DESCRIPTIONS[name],
        )


__all__ = ["TOOL_NAMES", "TOOLSET", "dispatch_tool", "register"]
