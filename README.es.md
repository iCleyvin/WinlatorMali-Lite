<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="128" height="128" alt="Icono de Winlator Mali Lite" />
</p>

# Winlator Mali Lite

[English](README.md)

**Un fork a medida para dispositivos de gama baja** de [Winlator Mali](https://github.com/GunaCharanTeja/WinlatorMali), de GunaCharanTeja (Fcharan), que hace todo el trabajo duro. Winlator Mali parte de [Winlator](https://github.com/brunodev85/winlator), de brunodev85, y de Winlator Bionic, de Pipetto Cripto. Gracias a todos.

Winlator Mali ejecuta juegos de Windows en móviles Android con GPU Mali (MediaTek, Exynos, Tensor) y también funciona con Adreno. Este fork lo conserva todo, arregla dos problemas que encontramos jugando con mando y añade algunas cosas para móviles más lentos: un DXVK ajustado para Mali, un HUD de «solo fps» y, en móviles con root, límites de velocidad por juego.

## Qué cambia este fork

- **Winlator ya no se queda con los dispositivos USB.** Winlator Mali se adueñaba de los mandos USB para hacerlos vibrar y se los quitaba a Android. Un mando que el móvil ya manejaba (uno de Xbox Series en un POCO X6 Pro) dejaba de llegar al juego y el aviso de permiso volvía una y otra vez, y en un Tecno Pova 5 tomó por mando algo que no lo era y congeló el teléfono entero al pedirlo. Ahora los mandos llegan al juego a través de Android, como en cualquier otra app. Lo único que se pierde es la vibración por USB.
- **Mantener pulsado un botón del mando ya no congela el juego.** Un botón que el juego ya había usado se le devolvía a Android como no atendido, y Android convertía la B mantenida en «Atrás» en cada repetición, 20 veces por segundo. En HyperOS cada una congelaba la pantalla entre 84 y 141 ms. Ahora el botón se queda en el juego.
- **App e icono propios.** Se instala como `dev.cleyvin.winlator`, al lado del Winlator Mali original, y cada app guarda sus propios contenedores.
- **Un DXVK hecho para GPU Mali.** La versión `1.10.3-mali` de DXVK solo cambia la biblioteca de Direct3D 9 de 32 bits: solapa los pases de dibujo, los corta menos y recuerda las respuestas de oclusión. Los juegos viejos de Direct3D 9 (sobre todo los de Unreal Engine 3) van más rápido en Mali; no añade ningún límite de fps. Código y detalles en [`dxvk-mali/`](dxvk-mali/).
- **Los contenedores nuevos hacen las cuentas x87 por la vía rápida.** Su «FEXCore Preset» empieza en «Intermediate + fast x87», que calcula la coma flotante x87 de los juegos viejos de 32 bits con 64 bits en vez de 80. En un Tecno Pova 5 (Helio G99), Brothers: A Tale of Two Sons pasó de unos 18 a 22–28 fps y Need for Speed: Most Wanted (2005) de 21–23 a 36 fps. Most Wanted se midió a 320×200 y con el coche parado en la salida. Después, en carrera y a 854×480, dio 37-38 fps con el preset nuevo. El preset hace más rápidos estos juegos, no a prueba de congelamientos: Brothers se congeló una vez con él en Proton 9.0. Los contenedores que ya tengas conservan su preset: elige «Intermediate + fast x87» en los ajustes del contenedor para cambiarlo. Si después un juego muestra física o geometría raras, vuelve a «Intermediate».
- **«FPS only» en el HUD.** Un botón en los ajustes del HUD deja en pantalla solo los fps, en pequeño, para ver cómo va un juego sin taparlo.
- **Ajustes por contenedor solo para root.** En móviles con root, la pestaña Advanced del contenedor trae una sección «Root only»: velocidad máxima de cada grupo de núcleos, velocidad mínima de la GPU y el uclamp, con solo las velocidades que da el propio móvil. Se aplican mientras ese juego está delante y se deshacen al salir. Bajar la velocidad máxima de la CPU puede evitar que un móvil caliente se frene de golpe. Sin root la sección no aparece; las opciones sin root de Ajustes siguen igual.
- **Los errores dicen qué pasó.** Cuando algo falla, la app dice qué y con el error exacto, en vez de fallar en silencio: al instalar los archivos del sistema (el archivo, el error del sistema y el espacio libre), al crear un contenedor (qué prefijo de Wine probó y por qué falló cada uno), al instalar contenidos, cuando no se pudo extraer un DXVK, VKD3D, driver o Box64 (se avisa al arrancar el juego y se reintenta la próxima vez) y en los ajustes de root (su rechazado, un valor que el kernel no acepta, valores que no se pudieron devolver). Un juego que se cierra antes de mostrar nada, que no llega a arrancar o que se cae deja un aviso al volver a abrir la app con el código de salida de Wine y sus últimas líneas; si a los 60 segundos no ha aparecido nada, la app dice si Wine sigue en marcha.
- **La sesión termina cuando termina el juego, también con Proton 10.** Proton 10 dejaba su escritorio abierto después de salir del juego: una pantalla negra de la que solo se salía por el menú. Ahora la app lo cierra cuando ya no queda ningún programa, y no se mete mientras un lanzador le pasa el turno a su juego.

## Instalar

1. Descarga `WinlatorMali-Lite.apk` de la [última versión](https://github.com/iCleyvin/WinlatorMali-Lite/releases/latest) e instálalo. Si Google Play Protect avisa de que la app se diseñó para una versión anterior de Android, toca **Más detalles** y luego **Instalar de todas formas**: Winlator apunta a esa versión a propósito, porque la necesita para ejecutar Wine, y el original hace lo mismo.
2. Ábrelo. La primera vez prepara su sistema de Windows, que tarda unos minutos.
3. Crea un contenedor y añade tu juego, igual que en Winlator Mali.

Todas las versiones van firmadas con la misma clave, así que cada una se instala encima de la anterior y conserva tus contenedores.

## Requisitos

| | |
|---|---|
| Android | 8.0 o superior, de 64 bits (arm64) |
| GPU | Vulkan; pensado para Mali, también funciona con Adreno |
| Espacio | Unos 2 GB para la app y su sistema, más tus juegos |

## Móviles probados

| Móvil | GPU | Juego | Resultado |
|---|---|---|---|
| POCO X6 Pro 5G | Mali-G615 MC6 | Need for Speed: Most Wanted (2005), detalle máximo, 1600×720 | De 66 a 76 fps en carrera. La peor imagen bajó de 141 ms a entre 58 y 66 ms con el arreglo de los botones |
| Tecno Pova 5 | Mali-G57 MC2 | Brothers: A Tale of Two Sons, gráficos originales, 854×480 | 31,8 fps en frío (el límite del propio juego) y de 25,6 a 26,1 cuando el móvil baja el ritmo para enfriarse |

Estas cifras son de los mismos dos arreglos aplicados a Winlator Mali 1.2.1. Brothers necesitó además algunos ajustes del contenedor para arrancar.

¿Lo has probado en otro móvil? [Abre un issue](https://github.com/iCleyvin/WinlatorMali-Lite/issues/new) con el móvil, el juego y cómo fue.

## Compilar

Igual que Winlator Mali: `./gradlew assembleStandardRelease` con el SDK 35 de Android, el NDK 29.0.14206865 y el submódulo `adrenotools` (`git submodule update --init`). La compilación descarga `imagefs.tzst` de las versiones publicadas de Winlator Mali.

## Licencia

MIT, como Winlator y Winlator Mali (ver [LICENSE](LICENSE)). Los componentes incluidos conservan sus propias licencias, que la app enumera en «Acerca de».
