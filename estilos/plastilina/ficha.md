# Plastilina 3D / stop motion
Estado: aprobado · v1.0

- **Se parece a:** un set en miniatura que alguien moldeó y fotografió cuadro a cuadro. Volúmenes redondeados, pequeñas irregularidades, piezas con peso y un acabado táctil. Sirve para historias, divulgación, demostraciones de objetos y escenas atmosféricas.
- **Colores (códigos orientativos):** elige 2–3 colores dominantes y un acento que guíe la mirada. No hay paleta obligatoria. Natural: salvia `#AAB691`, tierra `#876448` y terracota `#BD4D38`. Nocturno: azul tinta `#192638`, violeta `#4A4162` y ámbar `#FFC97F`. Didáctico: crema `#E0BB89`, verde petróleo `#3B797E` y rojo arcilla `#BB563E`.
- **Trazo, textura y sombras:** sin contorno dibujado por defecto. Modelar bordes suavizados, uniones, huellas o costuras pequeñas en puntos concretos. Textura mate anclada al objeto, sin ruido que cambie entre fotogramas. Sombras de contacto para que las piezas no floten. El brillo localizado es válido en agua, vidrio o una fuente de luz.
- **Personajes y proporciones:** formas reconocibles en silueta. Fijar escala, grosor y puntos de articulación de personajes y utilería. Si hay actuación, planear apoyos, miradas y transferencia de peso. Las deformaciones son pequeñas salvo que el guion pida una transformación claramente intencional.
- **Movimiento:** punto de partida de 10–15 poses por segundo en una exportación a 30 fps. Sostener poses cuando importe leer una reacción; usar más cambios en acciones rápidas. Anticipación corta, pausa al contacto y rebote moderado según el peso. El movimiento escalonado debe verse intencional, no como un error de reproducción.
- **Cámara y transiciones:** plano general para situar, plano medio para actuar y detalle para revelar material o mecanismo. La cámara puede moverse con más suavidad que las figuras; una luz fija y puntos de contacto estables mantienen el efecto de maqueta. Variar encuadres con la historia en vez de repetir posiciones.
- **Texto y subtítulos:** solo cuando ayuden. Colocarlos en el espacio libre de cada plano, con contraste y sin tapar caras, manos o el punto de contacto importante. Sin barras de capítulos ni rótulos fijos por defecto.
- **Sonido:** dar presencia a los materiales con sonidos pequeños, como roce, pisada, clic o golpe blando. Elegir ambiente y música según el género; si hay voz, debe quedar al frente.
- **Siempre:** conservar una silueta legible, continuidad de proporciones, escala y contacto. La paleta, la iluminación y el ritmo se adaptan al video.
- **Nunca:** imponer fondo crema o luz cálida a toda escena, cubrir el cuadro de huellas, dejar que tiemble todo a la vez o usar brillo de plástico en piezas que deberían parecer arcilla.
- **Motor:** sin exigencia de motor. Three.js fue usado para estas referencias; puede emplearse otro motor si conserva acabado, iluminación y cadencia.

## Referencias iniciales

| Captura | Qué reutilizar |
|---|---|
| [Naturaleza: maqueta de hongos](referencias/01-naturaleza.jpg) | Volúmenes orgánicos, color terroso, luz amplia y escala de maqueta. |
| [Ficción: robot en una habitación nocturna](referencias/02-ficcion-nocturna.jpg) | Silueta de personaje y contraste entre la linterna cálida y la luz fría de ambiente. |
| [Explicador: engranajes](referencias/03-mecanismo.jpg) | Piezas distinguibles por color, ángulo alto y sombras que ayudan a leer el volumen. |

Son tres renders estáticos originales, no capturas de la prueba en movimiento. Las referencias que se agreguen después pueden ampliar o corregir esta guía.

## Ejemplo aprobado

[Prueba de germinación](prueba-germinacion.md): 8 s, plano continuo, ritmo de stop motion y foley suave sin rótulos. Es una aplicación de la ficha, no una plantilla temática. El [ejemplo reproducible](ejemplo/LEEME.md) genera el video desde el código, sin reutilizar el MP4 ni archivos de otros proyectos.

Capturas: [gota](referencias/prueba-01-gota.jpg), [raíz](referencias/prueba-02-raiz.jpg), [brote](referencias/prueba-03-brote.jpg) y [cotiledones abiertos](referencias/prueba-04-cotiledones.jpg).

## Ajustes aprendidos en las pruebas
- **v0.2:** se separaron las reglas visuales del tema de la semilla. Se añadieron referencias de naturaleza, ficción y divulgación técnica.
- **v1.0:** la prueba confirmó que las poses retenidas, las sombras de contacto y la continuidad del objeto permiten leer cambios de forma en un solo plano. La ficha conserva paletas y encuadres variables según el tema.
