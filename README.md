# CUTLY — editor de vídeo profissional (Android)

Editor de vídeo completo para Android, estruturado em dois módulos Gradle:

- **`core/`** — lógica pura, sem dependência do Android: modelo de projeto (tracks, clipes,
  camadas, transições, legendas, ajustes), planejamento de sequências para composição
  (`SequencePlanner`), histórico de desfazer/refazer, FFT + detector de batidas,
  segmentação por silêncio, envelope de ganho, codecs JSON do projeto, perfis de
  desempenho e utilitários. Testado pela `coreCheck` (**145 verificações**).
- **`app/`** — interface e integração com media3: pré-visualização e exportação
  compartilham a mesma `Composition` (WYSIWYG), exportação em background via
  `ExportService` (foreground service), miniaturas, decodificação PCM, análise de
  quadros, legendas offline/online, overlay de texto/imagem, Ken Burns, filtros,
  cortes e ajustes de áudio com envelopes anti-clique.

## Requisitos de build

- JDK 17+
- Gradle 9.1.0 (wrapper incluso) / AGP 9.0.1 / Kotlin 2.2.0
- compileSdk 36, minSdk 23, targetSdk 35
- Android SDK local (SDK Manager) — o build usa AGP normalmente

```bash
./gradlew :core:check        # roda os testes do core (coreCheck)
./gradlew :app:assembleDebug # compila o APK
```

## Arquitetura

- **Composição única**: `CompositionFactory` monta uma `Composition` do media3 usada
  tanto pelo `CompositionPlayer` (preview) quanto pelo `Transformer` (exportação) —
  o que você vê é o que sai. Sequências: camadas de vídeo (índice 0 = topo), clipe
  principal, parceiro de transição e trilhas de áudio (música).
- **Transições**: `SequencePlanner` fatia os clipes em segmentos e define janelas de
  transição; `CutlyCompositorSettings` aplica alfa, letterbox e deslize por entrada.
- **Áudio**: `GainAudioProcessor` aplica ganho base + fades por clipe com guardas de
  10 ms para cortes secos sem estalos.
- **Persistência**: projeto em JSON (`filesDir/projects/<id>.json`), acesso a URIs
  persistente com fallback de re-resolução via MediaStore.
- **Exportação**: arquivo temporário em cache → `MediaStore` (`Movies/Cutly`) com
  notificação de progresso; resolução/FPS/qualidade limitados pelo perfil de
  desempenho (auto ou override manual em Configurações).

## Estrutura

```
core/src/main/kotlin/com/cutly/core/   # modelo, timeline, áudio, ai, json, perf
core/src/test/kotlin/                  # CoreTest (145 verificações)
app/src/main/java/com/cutly/editor/    # UI (home/editor/settings), engine, export
app/src/main/res/                      # layouts, strings, drawables, temas
```
