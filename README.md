# 📁 DustFiles

Gerenciador de arquivos + editor de código num app só — estilo **ZArchiver + Acode**.
Feito pra mexer nos bots (JS) direto do celular, sem ficar trocando de app.

**Criador: Benny** • Versão 1.0.0

## O que ele faz

### Gerenciador (estilo ZArchiver)
- Vê **todas as pastas do celular**, começando em `/storage/emulated/0`
- Tamanho de cada arquivo em **B / KB / MB / GB**, data de modificação, ícone por tipo
- Pasta mostra quantos itens tem dentro; em **Propriedades** ele calcula o tamanho total da pasta
- Espaço livre/total do aparelho no topo
- **Segurar** num arquivo/pasta abre as ações: abrir, renomear, copiar, recortar (mover),
  colar, apagar (com confirmação), compactar em `.zip`, propriedades, compartilhar
- **ZIP**: ver o conteúdo antes de extrair, extrair aqui, extrair em pasta com o nome do zip,
  compactar arquivo ou pasta inteira em `.zip` (com proteção contra zip-slip)
- Buscar por nome na pasta atual **e nas subpastas**
- Ordenar por nome, tamanho ou data; mostrar/ocultar arquivos ocultos
- Nova pasta e novo arquivo direto pelo app

### Editor (estilo Acode)
- Abre `.js .json .md .txt .html .css .py .sh .xml .yml` e outros arquivos de texto/código
- **Números de linha**, fonte monoespaçada, rolagem horizontal (código não quebra de linha)
- **Destaque de sintaxe** básico pra JS/JSON: palavras-chave, strings, comentários e números
- Salvar, **salvar como**, indicador de modificado (●), confirma antes de sair sem salvar
- **Buscar no texto** (próxima ocorrência), **ir pra linha**, desfazer/refazer
- Mostra linha e coluna do cursor
- Arquivo acima de 2 MB pede confirmação antes de abrir; acima de ~500 KB o destaque
  de sintaxe desliga sozinho pra não travar

### Visual
- Tema escuro azul/preto, feito pra usar de noite sem cansar a vista

## Como gerar o APK pelo GitHub (sem PC)

1. Crie um repositório novo no GitHub (pode ser privado), ex.: `DustFiles`.
2. Suba **todo o conteúdo desta pasta** (`DustFiles/`) pra raiz do repositório —
   pelo site do GitHub: **Add file → Upload files**, arraste os arquivos e pastas
   (incluindo a pasta oculta `.github`, senão não compila sozinho).
   > ⚠️ Não suba a pasta de sessão de nenhum bot (`QrCode/`, `qrCod/`) pra repositório
   > nenhum, nem privado. Este projeto não tem sessão nenhuma dentro.
3. Ao terminar o upload (push na branch `main`), o **GitHub Actions compila sozinho**.
   Pra compilar na mão: aba **Actions → Build DustFiles APK → Run workflow**.
4. Quando ficar verde ✅, clique na execução e baixe o artefato **DustFiles-APK**
   (vem um `.zip` com o `app-debug.apk` dentro).
5. No celular, extraia e instale o `app-debug.apk`. O Android vai avisar que é de
   "fontes desconhecidas" — permita instalar daquele app (normal pra APK fora da Play Store).

## Primeira abertura: permissão de todos os arquivos

Na primeira vez o app pede a permissão **"Acesso a todos os arquivos"**
(igual ao ZArchiver). Toque em **Permitir** e ative a chave na tela de configurações
que abrir. Sem isso ele não enxerga as pastas do celular.
Se pular sem querer, feche e abra o app de novo que ele pede outra vez.

## Limitações honestas (v1)

- É APK **debug** (sem assinatura de loja): instala normal no seu celular, mas não vai pra Play Store assim.
- ZIP: extrai e compacta `.zip` (e lê `.jar`/`.apk` como zip). Não abre `.rar`/`.7z` ainda.
- Editor: um arquivo por vez (sem abas ainda), destaque de sintaxe básico (não é o Acode completo).
- Arquivos muito grandes no editor podem ficar lentos — ele avisa antes.
- Apagar é definitivo (sem lixeira), por isso ele sempre confirma antes.

## Estrutura do projeto

```
DustFiles/
├── .github/workflows/build.yml   ← compila o APK no GitHub Actions
├── app/src/main/
│   ├── AndroidManifest.xml
│   ├── java/com/benny/dustfiles/
│   │   ├── MainActivity.kt       ← gerenciador de arquivos
│   │   ├── EditorActivity.kt     ← editor de código
│   │   ├── CodeEditText.kt       ← números de linha
│   │   ├── Highlighter.kt        ← destaque de sintaxe
│   │   ├── ZipUtils.kt           ← zip (extrair/compactar/listar)
│   │   ├── FileAdapter.kt        ← lista de arquivos
│   │   └── Utils.kt              ← tamanhos KB/MB/GB, ícones, cópia
│   └── res/                      ← telas, cores, ícone
├── gradlew / gradle/             ← Gradle 8.7 (wrapper incluso)
└── README.md
```

Android nativo em Kotlin, dependência única: AndroidX Core (só pro compartilhamento
de arquivos). MinSdk 24 (Android 7+), alvo Android 14.
