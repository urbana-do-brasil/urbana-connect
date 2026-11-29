# MVP #69 — estado da retomada da implementação

**Atualizado em:** 29/11/2026. **Branch:** `feature/69-mvp-integration`.

O limite de uso interrompeu os três recortes paralelos antes de eles virarem commits. A retomada recuperou o recorte de pagamento; os demais continuam pendentes.

## Integrado nesta retomada

- `#71`/`#72`: a cobrança conjunta passou a aceitar **cartão à vista** além de Pix, com os itens discriminados no Checkout hospedado do Asaas. A confirmação integral continua liberando cada unidade; o fluxo de uma unidade não foi alterado. Testes de serviço e de catálogo do checkout passaram.
- Documentação e fontes dos quatro briefings e do consentimento para menores foram versionadas, incluindo os JSONs de formulário e os manifestos de imagem.
- **Formulários oficiais:** o caminho completo de **Decor Interiores** está implementado (ficha dinâmica, respostas por pergunta, uploads por pergunta e revisão por item). Pintura, Fachada e Reforma continuam fechadas; consulte [`briefing-formularios-oficiais.md`](briefing-formularios-oficiais.md).

## Ainda não integrado
- **Consentimento para menores:** o desenho da API e do termo foi iniciado, mas armazenamento, página, configuração e gate de cobrança não foram concluídos. A cobrança ainda não exige esse aceite.
- **Dados fiscais:** a regra está documentada, mas a etapa de pagamento ainda não coleta nem envia o tomador ao Asaas.
- **Vários ambientes pelo chat:** a regra está documentada, mas a conversa ainda cria uma unidade por vez. A cobrança conjunta existe pela API e agora aceita cartão.
- **Avisos:** os três textos estão definidos e o transporte exists, mas nenhum modelo foi submetido ou ativado na Meta; o envio pago continua desligado.
- **Homologação:** o ensaio da #81 não foi executado e os pré-requisitos de Asaas sandbox, WhatsApp, agenda e acesso da arquiteta continuam pendentes.

## Próximo recorte recomendado

1. Formulários oficiais com respostas por pergunta e revisão por item.
2. Consentimento para menores e gate de cobrança.
3. Dados fiscais e conversa multiambiente.
4. Ensaio em homologação.

Nenhuma cobrança real, nota fiscal, mensagem externa ou deploy foi executado.
