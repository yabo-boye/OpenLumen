# libcflumen.arm64.bin: o que o driver do CF.lumen faz (RE de 12 dez 2026)

Binário: ELF aarch64, stripped, GCC 4.9 (2015), 203 KB. CF.lumen 3.74 (versionCode 374).

## Como é carregado e controlado
- É injetado no processo do SurfaceFlinger (log "LIBRARY LOADED FROM PID", "Installing %u hooks").
- Faz hook por PLT/GOT (tag de log LIBHOOK) de 16 funções GL e de `BnSurfaceComposer::onTransact`.
- Controle só por propriedade de sistema: `cflumen.control.v4`
  - `disabled`: desliga
  - `antiflicker...`: modo sem matriz (só força composição pela GPU)
  - `m0:m1:...:m15`: 16 floats separados por ':' = matriz 4×4
- No hook de onTransact, depois de chamar o original, relê a propriedade quando o código é 1008, 1014 ou 1015.
  O 1008 é o "desligar overlays do HWC" (força tudo pela GPU, para o shader dele rodar).

## A "curva" (o segredo)
No `glUseProgram`, se a matriz está ativa e o alvo é o framebuffer da tela (FBO 0, vigiado via glBindFramebuffer),
o driver clona o programa do SurfaceFlinger, reescreve o fragment shader e copia os uniforms. No fim do `main()` ele insere:

```glsl
uniform mat4 colorMatrix;
...
    gl_FragColor.rgb = gl_FragColor.rgb/gl_FragColor.a;      // só se há blend pré-multiplicado
    vec4 transformed = colorMatrix*vec4(gl_FragColor.rgb, 1);
    gl_FragColor.rgb = transformed.rgb/transformed.a;        // DIVISÃO PROJETIVA
    gl_FragColor.rgb = gl_FragColor.rgb*gl_FragColor.a;      // re-multiplica alfa
```

- Aplicado em valores com gama (sRGB codificado), não em luz linear.
- Com a 4ª linha da matriz ≠ (0,0,0,1), `w = a·r + b·g + c·b + d` e a saída vira `rgb' = (M·rgb + t) / w`:
  uma curva racional (tipo x·(1+k)/(1+k·x)) que levanta os tons médios. É assim que o CF.lumen fazia "gama"
  com uma única matriz, e por isso cinza claro sobre preto continua legível.
- Ele só injeta se o shader usa `gl_FragColor` e ainda não tem `uniform mat4 colorMatrix` (shaders do RenderEngine GLES, Android 5 a 8:
  `samplerExternalOES sampler`, `alphaPlane`).

## No S20 FE (LOS 24 / Android 17)
- O SurfaceFlinger usa o RenderEngine SkiaGL: os shaders são do Skia (sem `gl_FragColor`, sem PLT para gl*),
  então a injeção não tem onde pegar.
- Captura de 12 dez: `cflumen.control.v4 = disabled`, nenhuma libcflumen nos maps do SurfaceFlinger. O driver não está ativo.
- Matriz vista no SF (composição DEVICE, aplicada pelo HWC): `[[0.299,0.587,0.114,0][0.224,0.440,0.086,0][0,0,0,0][0,0,0,1]]`
  = R = luminância, G = 0,75×luminância, B = 0.
- Conclusão: no S20 o visual do CF.lumen vem só da escolha da matriz (linear, via 1015/HWC), e não da curva.
  Para o Papel, copiar a matriz dele é viável; já a curva exigiria injetar no Skia (outro projeto).
