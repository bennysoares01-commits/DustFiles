# DustFiles

Gerenciador de arquivos + editor de código num app só,
nas cores azul/preto. Feito pra mexer nos bots (JS) direto do celular, sem ficar
trocando de app.

**Criador: Benny** • Versão 3.8.0

> **v3.8.0** — **Letra sincronizada acompanhando a música**: ao abrir
> a letra no DustMusic, o app busca sozinho a letra com tempos numa
> fonte pública gratuita (LRCLIB), usando título, artista, álbum e
> duração da música. A linha atual fica destacada em azul e maior e a
> tela rola junto com a música; tocar numa linha pula pra aquele
> trecho, e rolar na mão pausa a rolagem automática por alguns
> segundos. A letra achada fica guardada no aparelho, então nas
> próximas vezes abre na hora e sem internet. Letra editada no app e
> arquivo .lrc ao lado da música continuam valendo mais que a online;
> apagar a letra também apaga a cópia guardada e não busca de novo
> até adicionar outra. Se não achar letra (ou estiver sem internet na
> primeira vez), aparece o aviso com a opção de adicionar a letra na
> mão. Precisa de internet só na primeira busca de cada música.
>
> **v3.7.0** — **Barra de rolagem rápida no editor**: na direita da
> tela, um polegar proporcional ao tamanho do arquivo aparece ao rolar
> e some depois de parado. Segurar e arrastar o polegar (ou tocar na
> faixa da borda) vai e volta pelo código inteiro rapidinho, com
> balãozinho mostrando a linha atual ("Ln 500 / 1200") durante o
> arrasto. Funciona no "Caber na tela" e na quebra de linha, sem
> travar em código gigante (o arrasto só muda a rolagem e o destaque
> acompanha a faixa visível) e sem atrapalhar o toque no código —
> a área do polegar é só a bordinha direita.
>
> **v3.6.0** — App com identidade própria: textos de entrada, avisos
> e documentação sem menção a outros apps; só DustFiles, DustRadio
> e DustMusic, criador Benny. Nenhuma mudança de comportamento.
>


> **v3.5.0** — **Editor "Caber na tela"** (padrão novo): cada linha do
> código fica **inteira numa linha só**, sem quebrar e sem rolar pro
> lado — a fonte diminui sozinha pra linha mais longa caber na largura
> da tela. Linha normal de bot (até ~120-160 caracteres) cabe inteira;
> o piso é **3,8sp** (pinça amplia pra ler): linha absurda (código minificado) não desce disso e
> nesse caso excepcional pode passar da tela. **Pinça** aumenta/diminui
> a fonte (zoom lembrado por aba) e **toque duplo** volta a caber na
> tela. No menu do editor: "Caber na tela", "Quebra de linha" e
> "Fonte maior/menor" — a escolha fica salva. Código gigante não trava:
> a maior linha é achada numa passada só (fora da tela principal em
> arquivo enorme) e o destaque continua só na faixa visível.
>
> **v3.4.0** — **Editor sem ir pro lado**: a quebra de linha vem
> **ligada por padrão** — linha longa quebra visualmente na largura da
> tela e a rolagem é só pra baixo. Número de linha aparece só na
> primeira linha visual de cada parágrafo (continuação sem número),
> guias de indentação e destaque seguem corretos, e a fonte do código
> diminuiu um pouco (14sp para 13sp) pra caber mais sem ficar ilegível.
> No menu do editor dá pra desligar a quebra (linha inteira rolando pro
> lado); a escolha fica salva. Arquivo gigante continua rápido:
> destaque só da faixa visível e números pelo cache, como antes.
>
> **v3.3.0** — **DustMusic completo**: abas em pílulas
> Vídeos | Músicas | Playlists | Pastas | Artistas | Álbuns com
> deslize pro lado trocando de aba; aba Vídeos toca os vídeos do
> aparelho; playlists corrigidas (adicionar pela tela cheia e voltar
> não mostra mais playlist vazia — tudo relê e grava na hora), com
> "Músicas curtidas" e "Recentemente tocado" automáticas, capa,
> contagem e prévia; selo LETRA na lista; mini-player arrasta pra
> cima pra expandir e pra baixo pra fechar; tela cheia arrasta pra
> baixo pra minimizar; menu da música em folha inferior com
> Adicionar à Playlist, Compartilhar, Visualizador, Velocidade
> (0.5x-2x), Definir como toque, Timer, Esconder e Excluir, além de
> editar título/artista/álbum; tela de letra cheia com rolagem
> automática (.lrc sincronizado ou letra embutida, sem busca online).
> Visualizador real pede permissão de microfone (só pra medir o
> áudio); sem ela, mostra animação aproximada avisada na tela.
>
> **v3.2.0** — Correções do teste no aparelho: a **capa da música**
> agora aparece na tela cheia do DustMusic (e no fundo desfocado,
> na lista, no mini-player e na notificação, tudo pelo mesmo
> caminho: capa do álbum, capa embutida no arquivo e miniatura do
> sistema como reservas). Na **DustRadio**, tocar numa estação
> sempre responde na hora ("Carregando...") e começa a tocar — o
> clique da linha foi reforçado pra estrela de favorito não
> engolir o toque, e qualquer falha do player agora avisa em vez
> de ficar em silêncio.
>
> **v3.1.0** — **DustRadio corrigida**: motor ExoPlayer (Media3) toca
> streams HLS (.m3u8), MP3/AAC e http (cleartext liberado só porque
> muitas estações transmitem em http; a lista vem da API pública
> Radio Browser), com "Carregando..." imediato ao tocar e aviso claro
> se a estação falhar. **DustMusic** ganha tela cheia "tocando agora"
> estilo Apple Music (capa grande arredondada, fundo com a capa
> desfocada, coração, equalizador do sistema, Letra embutida/.lrc e
> fila) e **playlists** (criar, adicionar segurando na música, tocar
> tudo, renomear, apagar).
>
> **v3.0.0** — **DustRadio** (rádios do Brasil online), **DustMusic**
> (músicas do aparelho em player próprio), notificação de reprodução com
> controles e botão X pra fechar, mini-player dentro do app, logo nova
> (pasta neon com DF e `</>`) e editor rápido em código gigante (destaque
> só da faixa visível, sem travar no final do arquivo).
>
> **v2.1.0** — ícones profissionais desenhados (vetoriais próprios, sem emoji):
> arquivo `.js` e genérico em documento branco com dobra, igual à referência;
> `.json` com `</>`; pasta laranja mantida; ícones próprios pra imagem, vídeo,
> áudio, zip, APK, PDF, texto e código. Botões das barras também viraram
> ícones desenhados. Nenhum emoji no app inteiro.

## O que ele faz

### Gerenciador de arquivos
- Lista densa: ícone/miniatura, nome, **data** embaixo, à direita **`<DIR>`** pra pasta
  e o **tamanho (KB/MB/GB)** pra arquivo; item **`..`** pra voltar
- Título = nome da pasta, subtítulo = caminho (`/storage/emulated/0/...`)
- Topo: voltar, buscar, ordenar, selecionar vários, menu
- **Barra inferior de status**: `Tipo: Pasta • Livre: X GB / Y GB` e
  `Pasta: nome • Tamanho: ...` (tamanho calculado em segundo plano)
- Botão flutuante **+** azul pra novo arquivo/pasta
- **Miniaturas reais** de imagens e vídeos, ícone do APK, dimensões da imagem e
  duração de áudio/vídeo no subtítulo
- **Segurar** abre menu inferior de ações: Abrir, Compactar para `*.zip`,
  Compactar..., renomear, copiar, recortar, apagar, propriedades, compartilhar
- **ZIP navegável**: tocar num `.zip` abre ele **como se fosse pasta** (entra nas
  subpastas, volta com `..`); a barra inferior mostra
  `Arquivo: nome.zip • Taxa de compressão: X%`. Texto dentro do zip abre no editor
  (salvar grava uma cópia fora do zip, ele avisa); imagem dentro do zip abre no
  visualizador
- Menu do zip: **Exibir, Extrair aqui, Extrair para `./<Nome>/`, Extrair...**
  (escolher a pasta destino), **Testar** (confere a integridade/CRC), Compactar...
  — tudo com proteção contra zip-slip
- **Seleção múltipla**: marcar vários e apagar/copiar/mover/compactar em lote
- Navega `Android/`, `Android/media/com.whatsapp` etc. como qualquer pasta; onde o
  Android bloqueia (`Android/data`, `Android/obb`), mostra mensagem clara
- Na raiz, voltar uma vez mostra **"Clique em Voltar para sair"**
- Abre qualquer tipo: texto/código no editor interno; imagem/vídeo/áudio/PDF no app
  do sistema; **APK instala** tocando nele; desconhecido oferece abrir como texto
  ou com outro app

### Editor de código (azul/preto)
- **Abas** de vários arquivos abertos (JS/XML/etc,  pra fechar, aba ativa com linha
  azul embaixo), cada uma guardando texto, posição e modificado
- Topo:  menu, nome do arquivo, caminho embaixo,  renomear, ▶ executar
  (avisa honestamente que executar vem no app de rodar bots; abre o Termux se tiver),
  ⋮ menu
- **Números de linha**, **guias de indentação** verticais discretas, **cores de
  sintaxe ricas** (palavras-chave rosa, strings, comentários azul-acinzentado,
  funções verde, propriedades ciano), **quebra de linha ligada por
  padrão** (código cabe na tela, rolagem só vertical; desligável no
  menu do editor, com a escolha salva)
- Barra inferior: ⋯, ⇥ Tab (insere/identa seleção), **SHIFT** (fileira de símbolos
  `{ } ( ) ; = =>`...), desfazer, refazer, buscar, salvar, ⋮
- Botão flutuante redondo pra rolar pro fim/início do arquivo
- Salvar, salvar como, ● modificado, confirma sair sem salvar (por aba e ao sair),
  buscar próximo, ir pra linha, linha/coluna do cursor
- Arquivo acima de 2 MB pede confirmação
- **Código gigante sem travar**: acima de ~60 KB o destaque de sintaxe colore
  só a faixa visível (e colore conforme você rola), os números de linha vêm de
  um cache com busca binária e o desfazer é agrupado — dá pra abrir e rolar
  arquivo de milhares de linhas sem engasgar no final. Limitação: um comentário
  `/* ... */` gigante que começa muito antes da tela pode colorir errado até
  você rolar perto do início dele

### DustRadio (rádio online)
- Rádios do **Brasil** pela fonte pública **Radio Browser** — precisa de
  **internet**; buscar por nome/cidade e tocar pra ouvir
- Toca em segundo plano: dá pra voltar pros arquivos e continuar ouvindo

### DustMusic (músicas do aparelho)
- Player das músicas locais do celular, estilo player de música: lista,
  tocar/pausar, próxima/anterior e capa quando o arquivo tem capa embutida

### Reprodução (DustRadio + DustMusic)
- **Notificação** com controles (tocar/pausar, próxima/anterior) e **X** pra
  fechar o player de vez
- **Mini-player** dentro do app enquanto você navega nos arquivos
- Permissões novas, explicadas: **internet** e **estado da rede** (streams da
  DustRadio), **serviço em primeiro plano de mídia** + **wake lock** (continuar
  tocando com a tela apagada), **notificações** (controles na notificação) e
  **áudio do aparelho** (lista da DustMusic no Android 13+). Sem conceder
  notificação, a música toca igual, só sem os controles na barra

## Como gerar o APK pelo GitHub (sem PC)

1. Crie um repositório novo no GitHub (pode ser privado), ex.: `DustFiles`.
   Se já tiver o da v1, é só subir os arquivos novos por cima.
2. Suba **todo o conteúdo desta pasta** (`DustFiles/`) pra raiz do repositório —
   pelo site do GitHub: **Add file → Upload files**, arraste os arquivos e pastas
   (incluindo a pasta oculta `.github`, senão não compila sozinho).
   >  Não suba a pasta de sessão de nenhum bot (`QrCode/`, `qrCod/`) pra repositório
   > nenhum, nem privado. Este projeto não tem sessão nenhuma dentro.
3. Ao terminar o upload (push na branch `main`), o **GitHub Actions compila sozinho**.
   Pra compilar na mão: aba **Actions → Build DustFiles APK → Run workflow**.
4. Quando ficar verde , clique na execução e baixe o artefato **DustFiles-APK**
   (vem um `.zip` com o `app-debug.apk` dentro).
5. No celular, extraia e instale o `app-debug.apk`. O Android vai avisar que é de
   "fontes desconhecidas" — permita instalar daquele app (normal pra APK fora da Play Store).

## Primeira abertura: permissão de todos os arquivos

Na primeira vez o app pede a permissão **"Acesso a todos os arquivos"**.
Toque em **Permitir** e ative a chave na tela de configurações
que abrir. Sem isso ele não enxerga as pastas do celular.
Se pular sem querer, feche e abra o app de novo que ele pede outra vez.
Pra instalar APK por dentro dele, o Android pode pedir também
"instalar apps desconhecidos" pro DustFiles.

## Limitações honestas (v3)

- É APK **debug** (sem assinatura de loja): instala normal no seu celular, mas não vai pra Play Store assim.
- **`.rar` e `.7z` não são suportados** (nem abrir, nem compactar) — só `.zip`
  (e `.jar`/`.apk` exibidos como zip). Nada de botão falso de 7z.
- `Android/data` e `Android/obb` podem ser **bloqueados pelo próprio Android**
  em versões novas — o app mostra o aviso em vez de travar.
- **DustRadio depende de internet e da estação**: stream pode cair, ficar fora
  do ar ou demorar pra começar — é o servidor da rádio, não o app. A lista vem
  da Radio Browser (fonte pública), então alguma estação pode estar morta ou
  com nome/capa errados; **capa nem sempre existe** (na DustMusic também: só
  aparece se o arquivo tiver capa embutida)
- Editor: destaque de sintaxe por regras próprias e **sem as
  setinhas de recolher bloco** (fold) por enquanto. Executar código (▶) ainda não
  roda no app — vem no app de rodar bots.
- Salvar arquivo aberto de dentro de um zip grava uma **cópia fora** do zip
  (em `Download/DustFiles/`), nunca altera o zip por dentro.
- Apagar é definitivo (sem lixeira), por isso ele sempre confirma antes.

## Estrutura do projeto

```
DustFiles/
├── .github/workflows/build.yml   ← compila o APK no GitHub Actions
├── app/src/main/
│   ├── AndroidManifest.xml
│   ├── java/com/benny/dustfiles/
│   │   ├── MainActivity.kt       ← gerenciador + zip navegável + seleção
│   │   ├── RadioActivity.kt      ← DustRadio (rádios do Brasil online)
│   │   ├── MusicActivity.kt      ← DustMusic (músicas do aparelho)
│   │   ├── PlayerService.kt      ← reprodução + notificação + mini-player
│   │   ├── EditorActivity.kt     ← editor com abas
│   │   ├── CodeEditText.kt       ← números de linha + guias de indentação
│   │   ├── Highlighter.kt        ← destaque de sintaxe
│   │   ├── ZipUtils.kt           ← zip (navegar/testar/extrair/compactar)
│   │   ├── FileAdapter.kt        ← lista densa + miniaturas
│   │   └── Utils.kt              ← tamanhos KB/MB/GB, ícones, cópia
│   └── res/                      ← telas, cores, ícone
├── gradlew / gradle/             ← Gradle 8.7 (wrapper incluso)
└── README.md
```

Android nativo em Kotlin, dependência única: AndroidX Core (compartilhamento e
instalação de APK via FileProvider). MinSdk 24 (Android 7+), alvo Android 14.
