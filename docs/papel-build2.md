# Papel, build 2: o que mudou, teste da folha e curva_hw

_Material de apoio feito por IA (Claude), 19 dez 2026._

## 1. Ponto preto, ponto branco e contraste em luz linear

O teste no HWC (19 dez) mostrou que a matriz do 1015 age em luz linear. Os sliders continuam em %, mas agora o valor é **% de cinza**, como o olho vê. Antes de ir para a matriz, ele é decodificado pela curva sRGB:

| Slider | Antes (linear direto) | Agora |
|---|---|---|
| Preto 2% | cortava ~15% dos cinzas | corta só abaixo de 2% de cinza (0,0015 linear) |
| Preto 3% | cortava ~19% | corta abaixo de 3% (0,0023) |
| Branco 93% | branco em 0,93 linear | branco em 93% de cinza (0,85 linear) |

- **O preto nunca sobe.** O contraste acima de 1 estica em torno do cinza 50% de verdade (0,214 linear, e não 0,5). Abaixo de 1 ele só baixa o branco, e o preto fica apagado.
- **Com o modo papel ligado, os níveis valem o dia todo**: também fora da janela do agendamento e no filtro de dia simples.
- **Relativo ao dim.** Abaixo de 4,4 nits o Papel escurece pela matriz. O corte de preto agora acompanha esse dim, então "3%" corta o mesmo tanto a 2 nits e a 200 nits.
- Padrões continuam neutros (preto 0, branco 100%, contraste 1). Abaixo de ~5% de cinza o corte fica no limite da precisão medida (0,004).

## 2. Modo claro: branco de papel de verdade

No card, a opção **Branco da tela (papel de referência)** tem: Tela (sem mudança), Sulfite, Caderno, Livro (pólen) e Kindle (e-ink). Cada papel muda duas coisas:
- **A cor do branco**: multiplicadores em luz linear, tirados do CIELAB típico de cada papel sob D65. Por exemplo, o pólen sai como R 1,00, G 0,88, B 0,69.
- **A refletância na curva de brilho**: sulfite 88%, caderno 85%, pólen 81% e e-ink 45%. Com o e-ink, a tela fica ~0,8 stop mais escura na mesma luz, como um Kindle.

Os sliders de matiz e amarelado continuam por cima, para ajuste fino.

**Tema claro/escuro pela luz** (opcional, vem desligado): com luz acima do limite (padrão 150 lux) o tema fica claro, e abaixo da metade disso fica escuro. A troca **só acontece quando a tela apaga**, usando a média dos últimos ~5 s de luz. Assim, nunca há clarão de tema trocando com a tela acesa. O comando usado é `cmd uimode night yes|no`.

## 3. Localização solar em segundo plano

Com a localização automática ligada no Agendamento, o serviço atualiza as coordenadas ao acender a tela, no máximo a cada 2 h. Ele tenta primeiro o caminho normal e, se não houver permissão em segundo plano, lê como root a última posição que o sistema já tem (`dumpsys location | grep -F 'Location['`). É só leitura: não pede GPS nem grava nada no sistema. Também roda quando só a curva solar do Papel usa a localização.

## 4. Curva de brilho "folha sob a mesma luz"

**Ideia.** A tela deve ter o brilho de uma folha de papel na mesma luz: mesma proporção, mesma hora e mesma cor. A curva de papel teórica é nits = refletância × lux / π. O teste da folha troca a teoria pelo olho da pessoa.

**Como fazer o teste (por película):**
1. Escolher a película que está no celular. Os pontos ficam guardados por película, porque ela muda tanto o que o sensor lê quanto o que o olho vê.
2. Em **Teste da folha**, tocar em **Começar o teste**. Aparece um quadro branco, e o brilho automático fica parado.
3. Segurar uma folha (de preferência a mesma do papel de referência, por exemplo a página de um livro) **ao lado do celular, no mesmo ângulo**, sem sombra da mão.
4. Mexer no slider (ou em −/+, 0,1 stop por toque) até o quadro parecer **tão claro quanto a folha**, sem olhar a cor.
5. **Gravar**. O ponto guarda o lux do sensor e os nits escolhidos.
6. Repetir em 3 a 5 ambientes diferentes: quarto escuro (só a luz da tela ou um abajur), sala à noite, sala de dia, perto da janela e, se der, sombra ao ar livre. Um ponto novo no mesmo ambiente (±0,15 década de lux) substitui o anterior.

**Como os pontos viram curva** (`PaperCalibration`, em core-engine):
- Entre os pontos, a curva é uma reta em log-lux × log-nits, então nunca dá degrau.
- Ela é forçada a nunca descer quando a luz sobe (regressão isotônica). Um ponto errado não faz uma sala mais clara dar uma tela mais escura.
- Além do último ponto, nos dois lados, ela segue a física do papel (nits proporcional a lux). Um ponto gravado no escuro (sensor em 0) segura o piso.
- Com pontos para a película atual, os fatores chutados da película não entram. A faixa "No claro" e os ajustes por faixa continuam valendo por cima (padrão 0). O "No escuro" só vale sem pontos.
- O card mostra o "papel %" de cada ponto (nits × π / lux). Se o valor ficar parecido em todos, a pessoa quer a tela igual a papel. Se subir no escuro, o olho pede mais que papel ali, o que é comum por adaptação.

**Perfil por película** = os pontos daquela película. Sem pontos, valem os valores iniciais (fosca: sensor ×1,15 e tela +0,15 stop; lisa: ×1,05 e +0,05). A película fosca já levanta o preto sozinha, com o reflexo da sala, como o e-ink. Por isso o software **não** levanta preto para ela.

## 5. curva_hw: recomendação

**Remover e não fazer A/B.** Motivos:
- O Yabō já desinstalou o módulo em 13 dez, e o teste do HWC rodou sem ele.
- O que ele percebia como "falta de contraste/ponto preto" agora sai na matriz, que muda na hora, sem reboot, e tem padrão neutro.
- Uma curva de gama no GC levanta os cinzas escuros. No AMOLED isso é pixel aceso, que a regra proíbe.
- Cada troca de curva no GC exige reboot, e o uso semanal dele é limitado.

O GC fica guardado para um caso só: se um dia for preciso uma curva de verdade (formato, e não só cortar ou esticar). Os zips podem continuar arquivados em `~/Downloads/s20-lineage24/curva-hw/`. Nada a fazer no aparelho.

## 6. Build 3 (19 dez)

- **Aprendizado.** "Mais escuro / Mais claro" no card: cada toque muda 1/3 de stop **naquele ambiente** e fica guardado por película. A correção em qualquer luz é uma média com peso gaussiano em log-lux (meia década de largura), puxada para zero longe dos pontos. Uma correção na sala à noite mexe na sala à noite e nos vizinhos, mas não no sol. Vale por cima da curva de papel ou da curva da folha. "Esquecer o aprendido" zera.
- **Mão e inclinação.** No modo contínuo, uma mudança só conta se durar: 0,5 s normalmente, 1 s para saltos grandes (≥1,5 stop) para cima e 1,5 s para baixo. A mediana passou a 5 amostras (~0,8 s). Zona morta 0,35 stop e deriva lenta 0,2 stop/3 s. Uma lâmpada que acende ou apaga dura, então é seguida; mão e inclinação somem antes do tempo.
- **Cor no ritmo do olho.** A cor automática (pouca luz, curva solar, ambiente) desliza com constante de 25 s (~90% em 1 min, como a adaptação cromática), em passos de 1,5 mired, que não dá para ver. Ajuste manual muda na hora.
- **Folha sem ponto no escuro:** o "No escuro" volta a segurar o piso.
- **"Nunca mais fria":** marcado como experimental. O sensor de cor do S20 entrega 8 canais crus e nenhum é Kelvin (leitura de 19 dez).
