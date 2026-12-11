# DualSound – Bluetooth Sync (Moto G34 5G)

> Código ESCRITO mas NÃO compilado nem testado em aparelho (sem Android SDK no ambiente de criação).
> Se o Android Studio apontar erros de compilação, copie as mensagens e peça a correção.

## 1. Análise de viabilidade (Moto G34 5G: Snapdragon 695, BT 5.1, A2DP/LE, jack P2, Android 14)

| Caminho | Viável? | Por quê |
|---|---|---|
| 2 caixas A2DP simultâneas, 1 app | **Provavelmente NÃO** | O Android pode manter várias conexões, mas roteia o áudio para UMA saída A2DP ativa. Trocar a ativa exige API de sistema (permissão privilegiada). O recurso "Dual Audio" é de fabricante (ex.: Samsung), não do Android puro. O app TENTA (setPreferredDevice + getRoutedDevice) e mostra o que ocorreu. |
| LE Audio / Auracast (transmitir a N receptores) | **NÃO neste aparelho** | LE Audio exige BT 5.2+ (LC3, canais isócronos); o aparelho é BT 5.1. A aba Diagnóstico consulta o sistema. |
| **Modo Rede: 2 celulares, 1 caixa cada**, relógio comum por Wi-Fi | **SIM** | Cada celular usa a única A2DP que o Android permite. Sincronia por troca de pings UDP (estilo NTP) + correção de cursor. Limite: jitter do Wi-Fi e latência de cada caixa. |
| Recurso nativo das caixas (JBL PartyBoost, Sony Party Connect, TWS/Stereo pairing etc.) | **SIM, melhor sincronia** | As caixas se sincronizam entre si; o celular fala com uma só. |
| Transmissor Bluetooth no P2 com saída dupla | **SIM (hardware)** | O celular tem jack 3,5 mm; transmissores "dual link" enviam para 2 receptores. |

Limites físicos (valem para qualquer solução): o Android NÃO informa a latência do A2DP; cada caixa tem buffer/firmware próprio (tipicamente 100–300 ms, variável entre modelos e codecs SBC/AAC). Por isso **não existe atraso zero garantido**; o app mede e compensa, com erro residual de alguns ms a dezenas de ms.

## 2. Arquitetura
- `Engine`: 1 `AudioTrack` por saída, todos seguindo o mesmo relógio de referência (`Clock`). Antes de cada escrita calcula o quadro esperado no instante da apresentação e corrige o cursor (pula/silêncio) com tolerância de 3 ms. Atraso por caixa = (maior latência − latência da caixa) + ajuste fino.
- Guarda anti-eco: se as duas saídas forem roteadas ao MESMO dispositivo, a 2ª é desligada e o app avisa (nada de "dual" falso).
- Calibração/Teste: cliques de 2 ms tocados e gravados pelo microfone; detecção de onset; mediana de 8 cliques. O resultado inclui viés fixo do microfone, então só DIFERENÇAS entre medições são confiáveis.
- Rede (`Net.kt`): UDP porta 49555; seguidor estima offset com as 8 amostras de menor RTT de 40 pings e reestima a cada 15 s.

## 3. Compilar e instalar
1. Android Studio (Koala+), abrir a pasta `DualSound`, aguardar o Gradle Sync (JDK 17).
2. Celular: Configurações > Sobre > toque 7x em "Número da versão" > Opções do desenvolvedor > Depuração USB.
3. Conectar por USB e clicar Run, ou **Build > Build APK(s)**; o APK fica em `app/build/outputs/apk/debug/app-debug.apk`. Copie para o celular e instale (permitir fontes desconhecidas).
4. Aceite as permissões de Bluetooth e Microfone.

## 4. Roteiro de testes no seu Moto
1. Pareie e conecte as 2 caixas em Ajustes Bluetooth. Aba **Diagnóstico**: veja quantas "saídas A2DP visíveis ao app" aparecem.
2. Toque em **Sondar roteamento**. Se disser "MESMO dispositivo", o Android bloqueou: use o Modo Rede ou recursos das caixas.
3. **Calibrar**: deixe só a Caixa 1 ativa, calibre; troque para a Caixa 2 (mesma posição), calibre. Anote a diferença.
4. **Teste > Ambas juntas** com o microfone equidistante: a separação deve cair para poucos ms. Use "Só Caixa 1/2" para ver quem adianta e ajuste o "Atraso extra".
5. Modo Rede: celular A = mestre (mostra o IP); celular B = seguidor (digite o IP). Carregue a mesma música nos dois, calibre e toque.

## 5. Limitações conhecidas
- Reprodução só com o app aberto (sem serviço em segundo plano).
- Música decodificada inteira em memória (limite de 15 min).
- A calibração pressupõe ambiente silencioso; o atraso medido varia entre conexões (recalibre).


## Compilar APK pelo celular usando GitHub Actions
Depois de enviar o conteúdo desta pasta para um repositório GitHub, abra **Actions**, escolha **Compilar APK DualSound** e toque em **Run workflow**. Ao terminar, baixe o artefato **DualSound-APK** da execução.
