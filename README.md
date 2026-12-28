# Infinite Fingers

App Android que enxerga sua mão pela câmera e solta técnicas com efeitos especiais em tempo real. Grava vídeo e tira foto.

| Técnica | Gesto |
|---|---|
| **Azul** (atrai) | Só o indicador erguido; sacuda para lançar |
| **Vermelho** (repele) | Indicador e médio erguidos já colados; sacuda para lançar |
| **Vazio roxo** | Indicador, depois o médio separado, junte os dois e sacuda |
| **Expansão de domínio** | Cruze o médio sobre o indicador por meio segundo, ou use o botão |
| **Infinito** | Mão aberta, dedos separados |
| **Raio negro** | Feche o punho até faiscar e dê um soco |

Tocar na tela também dispara, e o tiro vai para onde os dedos apontam. Há quatro estilos (Cinemático, Relâmpago, Vazio e Galáxia), e cada um muda o roxo, o azul e o vermelho.

## Compilar

Precisa de JDK 17+ e do Android SDK 35 (ou só abra no Android Studio).

```
./gradlew assembleRelease        # app/build/outputs/apk/release/app-release.apk
./gradlew testDebugUnitTest      # testes dos gestos
```

Requer Android 10 ou mais novo. Tudo roda no aparelho, sem internet.

## Como funciona

- `vision/HandTracker`: MediaPipe acha os 21 pontos da mão; com o domínio aberto, também recorta a pessoa do fundo.
- `engine/`: classifica a pose e roda a máquina de estados das técnicas. Kotlin puro, testável sem celular. Os limiares de gesto ficam aqui.
- `gl/FxRenderer`: câmera → efeitos → tela e vídeo, numa thread de OpenGL ES 3. Baixa a resolução sozinho em aparelhos lentos.
- `gl/Quality`: escolhe o modo leve (30 qps, shader enxuto) no Galaxy A31 e em aparelhos com pouca memória.
- `assets/shaders/effects.frag`: o visual de todos os efeitos.
- `audio/SoundBank`: sons sintetizados no aparelho.

A `app/testes.keystore` é uma chave de testes, pública de propósito. Para publicar na Play Store, use uma chave própria.
Os modelos em `assets/` são do [MediaPipe](https://ai.google.dev/edge/mediapipe) (Apache 2.0).
