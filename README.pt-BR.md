# BoxForever

[Русский](README.md) | [English](README.en.md) | [Español](README.es.md) | [Português (Brasil)](README.pt-BR.md)

> [!IMPORTANT]
> O desenvolvimento do BoxForever está temporariamente pausado enquanto reformulamos o núcleo do emulador. O desenvolvimento será retomado em janeiro de 2027. Agradecemos a compreensão.
>
> **O BoxForever ficará ainda melhor e mais fácil de usar!**

![BoxForever, emulador do Xbox original para Android](assets/branding/BoxForever-README-EN.png)

O BoxForever é um emulador do Xbox original para Android. Requer um dispositivo ARM64 com Android 9 ou posterior.

**[Baixar APK 3.2.4](https://github.com/Wannamingo/BoxForever/releases/download/boxforever-v3.2.4/BoxForever-3.2.4-release.apk)** · [Versão, código-fonte e SHA-256](https://github.com/Wannamingo/BoxForever/releases/tag/boxforever-v3.2.4) · [Histórico de versões](https://github.com/Wannamingo/BoxForever/releases)

[Site oficial do BoxForever](https://boxforever.net/pt-br/) · [Jogar pela internet](https://boxforever.net/pt-br/#play-over-internet) · [Host para Windows](https://github.com/Wannamingo/BoxForever/releases/download/boxforever-v3.2.4/BoxForever-Host-Windows.exe)

## Apoie o BoxForever

[![PayPal](https://img.shields.io/badge/PayPal-003087?style=for-the-badge&logo=paypal&logoColor=white)](https://paypal.me/BoxForever) [![GoDonate — contribuir em rublos](https://img.shields.io/badge/GoDonate-RUB-FACC15?style=for-the-badge)](https://godonate.ru/@boxforever)

## Novidades do BoxForever 3.2.4

- **Central de configurações.** As configurações gerais e por jogo têm um layout adaptável. A busca abre a seção correspondente e cada jogo mostra seus ajustes personalizados.
- **Rede local.** Nos dispositivos testados, as partidas System Link na mesma rede são encontradas automaticamente.
- **Tela ampla do Xbox.** O novo atalho ativa a tela ampla do Xbox e define a proporção de saída como Automática. [#91](https://github.com/Wannamingo/BoxForever/issues/91)
- **Biblioteca.** O contorno de foco permanece dentro da grade e a seleção acompanha o jogo ao navegar e voltar. [#84](https://github.com/Wannamingo/BoxForever/issues/84)
- **Núcleo FEX.** Melhorias na memória do sistema emulado, no carregamento de seções XBE, nos temporizadores e na restauração de estados.

[Notas completas da versão](https://github.com/Wannamingo/BoxForever/releases/tag/boxforever-v3.2.4)

## Modos da biblioteca

### Pulso

<a href="docs/screenshots/3.2.3/pulse.png"><img src="docs/screenshots/3.2.3/pulse.png" alt="Uma grade de capas de jogos de Xbox em quatro colunas." width="760"></a>

| Vitrine | Lista compacta |
| :---: | :---: |
| <a href="docs/screenshots/3.2.3/showcase.png"><img src="docs/screenshots/3.2.3/showcase.png" alt="A capa de Fable ampliada à esquerda e uma grade de outros jogos à direita." width="340"></a> | <a href="docs/screenshots/3.2.3/compact-list.png"><img src="docs/screenshots/3.2.3/compact-list.png" alt="Títulos, miniaturas e gêneros de jogos em duas colunas." width="340"></a> |

| Carrossel de ponta a ponta | Carrossel em perspectiva |
| :---: | :---: |
| <a href="docs/screenshots/3.2.3/edge-to-edge-carousel.png"><img src="docs/screenshots/3.2.3/edge-to-edge-carousel.png" alt="A capa de Beyond Good &amp; Evil no centro de uma fileira de caixas." width="340"></a> | <a href="docs/screenshots/3.2.3/perspective-carousel.png"><img src="docs/screenshots/3.2.3/perspective-carousel.png" alt="Beyond Good &amp; Evil à esquerda, com as demais caixas diminuindo para a direita." width="340"></a> |

| Arco | Película |
| :---: | :---: |
| <a href="docs/screenshots/3.2.3/arc.png"><img src="docs/screenshots/3.2.3/arc.png" alt="Títulos em arco à esquerda, a capa do jogo selecionado à direita e a descrição abaixo." width="340"></a> | <a href="docs/screenshots/3.2.3/filmstrip.png"><img src="docs/screenshots/3.2.3/filmstrip.png" alt="Capas na vertical à esquerda, com o título e a descrição de Beyond Good &amp; Evil à direita." width="340"></a> |

## Banco de dados de compatibilidade

O catálogo reúne 1.021 fichas de jogos do Xbox original e 1.911 observações sobre 759 jogos. Pesquise por nome ou Title ID, alterne entre fichas e lista e filtre por emulador, dispositivo, driver ou fonte. Os relatórios de BoxForever, hakuX e xbased aparecem separadamente. Cada relatório indica a versão e as condições conhecidas. Uma cena que funciona não garante que o jogo possa ser concluído.

**Ajude a ampliar o banco enviando relatos de jogos que funcionam e de problemas.**

- **No site** — abra um jogo no catálogo e selecione a opção para adicionar um relatório. Inclua a versão do emulador, o dispositivo, o resultado e, se possível, a cena.
- **No aplicativo** — abra o relatório de compatibilidade pela ficha do jogo ou pelo menu de pausa, confira o resumo da sessão e confirme o envio.

Os relatórios passam por moderação. O aplicativo só envia o resumo após a sua confirmação.

[Abrir o catálogo e adicionar um relatório](https://boxforever.net/games/#build=boxforever&lang=pt-br)

## Do BoxForever 3.1.9

- Ajuste experimental da frequência do Xbox por jogo nos modos de 50 Hz e 60 Hz.
- Atalhos para sair, biblioteca e configurações em tela cheia, e relatórios que preservam os intervalos dos quadros durante a pausa.
- Corrigimos a faixa preta à direita em Arctic Thunder e a névoa verde nas cenas testadas de Psychonauts.

[Notas completas da versão (inglês)](https://github.com/Wannamingo/BoxForever/releases/tag/boxforever-v3.1.9#english)

## Do BoxForever 3.1.8

- Corrigidos o travamento no primeiro pátio de The Sands of Time e o brilho persistente após o primeiro Speed Kill em The Two Thrones.
- Arctic Thunder chega à corrida. Corrigida a renderização dos espectadores em Top Spin.
- Os estados rápidos procuram arquivos abertos no disco Xbox atual. O menu de pausa mantém a configuração do HUD de uma linha.

[Notas completas da versão (inglês)](https://github.com/Wannamingo/BoxForever/releases/tag/boxforever-v3.1.8#english)

## Do BoxForever 3.1.7

- Mantenha os botões de toque pressionados com um toque e solte com outro. Uma macro pode manter LT e RT pressionados juntos.
- Corrigimos o som de NFS Carbon, a inicialização de Republic Commando e os gráficos de Legacy of Kain: Defiance. As duas edições de Prince of Persia da Akella testadas agora iniciam.
- L1/R1 alternam os grupos da biblioteca. Exporte capas, personalize as ações de pausa e adicione o controle do HUD às configurações rápidas.

[Notas completas da versão (inglês)](https://github.com/Wannamingo/BoxForever/releases/tag/boxforever-v3.1.7#english)

## Recursos introduzidos no BoxForever 3.1.6

- A barra compacta vem ativada. A busca ocupa o espaço livre. L1/R1 percorrem a barra, os jogos ou as seções de configurações conforme o foco.
- O BoxForever Host abre jogos XISO do seu PC pelo Tailscale. Os jogos do Host e SMB aparecem em Pasta de rede.
- Combine botões do Xbox como X+Y com macros no toque ou no controle físico. Escolha 1×, 1,5× ou 2× no menu de pausa.
- O limite de FPS controla os quadros exibidos independentemente do relógio do jogo. Foi corrigido o céu branco no início de Spider-Man 2.
- Exclua todas as predefinições Slang importadas de uma vez. Foi corrigida a sobreposição de linhas nas configurações de shaders.

[Notas completas da versão (inglês)](https://github.com/Wannamingo/BoxForever/releases/tag/boxforever-v3.1.6#english)

## Recursos introduzidos no BoxForever 3.1.5

- Volte a um ponto de retrocesso ou segure o botão configurado no controle para acelerar em 1,5× ou 2×.
- A corrida de OutRun 2006 acompanha o avanço rápido. O áudio continua ao gravar os pontos, e uma correção do Vulkan do sistema reduz a cintilação das texturas no RG476H.
- Capas maiores nos carrosséis, barra compacta, opção de repetir o download das capas e vibração opcional.
- Importações repetidas do Slang são deduplicadas. Shaders e trainers importados podem ser excluídos individualmente.
- Abra a pausa pelo botão na tela ou pelo controle. No perfil de tiro, deslize para mirar.

[Notas completas da versão 3.1.5 (inglês)](https://github.com/Wannamingo/BoxForever/releases/tag/boxforever-v3.1.5#english)

## Recursos introduzidos no BoxForever 3.1.4

- Corrigida uma falha no OutRun 2006 durante os vídeos de abertura ao restaurar a escrita em todos os mapeamentos da página do convidado.
- As sombras dinâmicas de Splinter Cell foram restauradas e a geometria que desaparecia com o Vulkan do sistema na Mali-G57 foi corrigida.
- Novo efeito VHS ajustável e importação beta de predefinições Slang de arquivos ZIP ou pastas em Tela e imagem → Shaders.
- Alterar ordem agora rola com as outras ações do menu de pausa e pode ser movido como qualquer outro item.

[Notas completas da versão 3.1.4 (inglês)](https://github.com/Wannamingo/BoxForever/releases/tag/boxforever-v3.1.4#english)

## Recursos introduzidos no BoxForever 3.1.1

- O assistente de migração do 2.0.0 mostra o conteúdo do backup, protege os slots ocupados e permite criar um backup antes de prosseguir.
- A biblioteca agora tem favoritos, coleções e capas personalizadas para qualquer jogo.
- Compare as versões local e na nuvem do slot 1 por data, dispositivo e imagem. Restaure uma cópia em um slot livre.
- Escolha o perfil de toque na página do jogo ou na pausa. Em Halo 2, mire e atire com um dedo. Burnout 3 oferece volante ou setas, pedais e giroscópio.
- Correções gráficas em Halo 2, Area 51, Republic Commando, Max Payne 2 e Midtown Madness 3. Melhor atualização de texturas e suporte a mais seções em XBE.
- Crie um relatório local na página do jogo ou na pausa com o driver Vulkan, os ajustes e as métricas disponíveis.

[Notas completas da versão 3.1.1 (inglês)](https://github.com/Wannamingo/BoxForever/releases/tag/boxforever-v3.1.1#english)

## Recursos introduzidos no BoxForever 3.0.0

- **Saves na nuvem.** Sincronize o slot 1 entre dispositivos pelo Google Drive ou Yandex Disk. Escolha uma pasta, crie subpastas e consulte os saves por jogo, data e prévia.
- **Transferência de progresso.** Exporte o progresso do Xbox, os slots selecionados e as configurações de cada jogo em um ZIP. Compartilhe slots pelo Android, renomeie e proteja os slots manuais.
- **Biblioteca e menu de pausa.** Busque jogos, abra-os e carregue saves durante a verificação da biblioteca. As principais ações aparecem na primeira tela de pausa. A busca nas configurações leva diretamente ao controle correspondente.
- **Imagens e configurações por jogo.** Abra imagens Xbox DVD CHD no microSD, crie atalhos no Android, instale DLCs, aplique patches xdelta e use pacotes de texturas HD. Ajuste a escala de 0,5× a 4× em passos de 0,25× e escolha entre 64 e 128 MiB de memória do Xbox.
- **Compatibilidade.** Corrigido o travamento após o logotipo da Ubisoft em *XIII*, além de clarões e falhas brancas na folhagem em cenas testadas de *Psychonauts* com o driver Mali-G57 r40p0 do sistema.

[Notas completas da versão 3.0.0 (inglês)](https://github.com/Wannamingo/BoxForever/releases/tag/boxforever-v3.0.0#english)

## Recursos introduzidos no BoxForever 2.0.0

- **CCI no microSD.** Abra diretamente imagens de arquivo único ou divididas em várias partes.
- **Replay em vídeo e lupa.** Salve replays em MP4 a 720p e 30 FPS com o áudio do jogo. Segure Select + R3 para ampliar a imagem em 2× e desloque a área visível com o analógico esquerdo.
- **Configurações por jogo.** Escolha o driver Vulkan, configure o giroscópio para dirigir ou mirar e calibre a pistola de luz por toque.
- **Mods e cheats offline.** Escolha o pacote que fornece um arquivo em conflito, use os 964 trainers ETM incluídos, importe trainers XBTF ou crie suas próprias regras.
- **Compatibilidade.** Foram corrigidos quadros incompletos e corrupção do cache em *Kung Fu Chaos*, além da renderização de prédios distantes em *Crazy Taxi 3* com Adreno 730 e Qualcomm 0615.60. Os mods de 60/120 FPS de *Forza Motorsport* são compatíveis com o Title Update 0x301.
- **Recursos experimentais.** Assistente do Insignia / Xbox Live e driver opcional Unified 0.5.15 G52 Index Arena. O login no Insignia e as partidas online ainda precisam ser verificados. O Unified exige Android 12 ou posterior.

[Alterações e resultados dos testes (inglês)](releases/2.0.0.md#english)

## Instalação

1. Baixe o APK assinado. A versão 3.1.8 usa o pacote `io.github.wannamingo.boxforever`, então o Android a instala separadamente da versão pública 2.0.0. Mantenha a instalação anterior até transferir e conferir os dados necessários. Atualizações com o mesmo identificador preservam os dados do aplicativo.
2. Na biblioteca, selecione a pasta com suas imagens ISO, XISO, CCI, CHD ou CSO. Você também pode abrir jogos a partir de pastas com `default.xbe`.
3. Escolha um driver global nas configurações ou um driver específico na página do jogo. As opções incluem Vulkan do sistema, MaliSX2 0.6.1, Unified 0.5.1, Unified 0.5.15 experimental e importação de ZIP.

O replay em vídeo exige Android 10 e codificação H.264 por hardware.

Baixe os dois XML, atualize ES-DE/custom_systems e reinicie o ES-DE por completo. Selecione BoxForever (Standalone) para Xbox. [Configuração do ES-DE para 3.1.3](https://github.com/Wannamingo/BoxForever/releases/download/boxforever-v3.1.3/BoxForever-3.1.3-ES-DE.zip)

## Compatibilidade

O BoxForever é compatível com ANBERNIC RG477M (Mali-G615), RG476H (Mali-G57), RG Vita Pro e RG Rotate (Mali-G52). A compatibilidade varia conforme o jogo, o dispositivo e o driver. [Jogos testados (inglês)](docs/COMPATIBILITY.en.md) · [Configurações e dados dos jogos](docs/GAME_DETAILS.md)

## Compilação e código-fonte

O código da versão 3.2.4 está disponível na tag `boxforever-v3.2.4` e em um ZIP na página da versão. Para compilar, baixe o repositório com o submódulo FEX e instale as dependências nativas indicadas no guia. [Guia de compilação para Android (inglês)](https://github.com/Wannamingo/BoxForever/blob/boxforever-v3.2.4/android/README.md)

## Licença e créditos

O hakuX é software livre sob a **GPLv3 ou posterior**. O fork do FEX e a APU baseada no xemu mantêm seus créditos e licenças. O BoxForever não tem vínculo com a Microsoft ou a ANBERNIC. Jogos, BIOS, imagens de disco rígido, dados de usuário e chaves privadas de assinatura não são distribuídos. [COPYING](COPYING) · [LICENSE](LICENSE) · [Licenças](licenses/) · [Projeto hakuX](https://github.com/rfandango/hakuX)

## Histórico do projeto

Consulte as versões anteriores, as medições de desempenho e os testes de compatibilidade. [Histórico em inglês](README.en.md#project-history) · [Histórico em russo](README.md#история-проекта)
