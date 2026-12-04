# BoxForever

[Русский](README.md) | [English](README.en.md) | [Español](README.es.md) | [Português (Brasil)](README.pt-BR.md)

![BoxForever, emulador de la Xbox original para Android](assets/branding/BoxForever-README-EN.png)

BoxForever es un emulador de la Xbox original para Android. Requiere un dispositivo ARM64 con Android 9 o posterior.

**[Descargar APK 3.1.2](https://github.com/Wannamingo/BoxForever/releases/download/boxforever-v3.1.2/BoxForever-3.1.2-release.apk)** · [Versión, código fuente y SHA-256](https://github.com/Wannamingo/BoxForever/releases/tag/boxforever-v3.1.2) · [Historial de versiones](https://github.com/Wannamingo/BoxForever/releases)

[Sitio oficial de BoxForever](https://wannamingo.github.io/BoxForever/)

## Apoya a BoxForever

[![PayPal](https://img.shields.io/badge/PayPal-003087?style=for-the-badge&logo=paypal&logoColor=white)](https://paypal.me/BoxForever) [![GoDonate — apoyar en rublos](https://img.shields.io/badge/GoDonate-RUB-FACC15?style=for-the-badge)](https://godonate.ru/@boxforever)

## Novedades de BoxForever 3.1.2

- **Carreras.** Selecciona manualmente el perfil de carreras para cualquier juego y reasigna el acelerador, el freno y otros botones táctiles por juego.
- **Ajustes.** Los gráficos y FPS, las partidas en la nube, las copias de seguridad y la migración tienen sus propias secciones. La búsqueda muestra la sección y el valor actual de los ajustes compatibles.
- **Pausa y biblioteca.** Fija hasta cuatro ajustes rápidos en la pausa. La biblioteca recupera el foco del mando al volver de la ficha del juego.
- **Forza Motorsport.** Se corrigieron los huecos en el follaje y el parpadeo del cartel probado en Maple Valley Raceway Short en RG476H con Vulkan del sistema a 1×.

[Notas completas de la versión 3.1.2 (inglés)](https://github.com/Wannamingo/BoxForever/releases/tag/boxforever-v3.1.2#english)

## Funciones introducidas en BoxForever 3.1.1

- El asistente de migración desde 2.0.0 muestra el contenido de la copia, protege las ranuras ocupadas y permite guardar una copia nueva primero.
- La biblioteca ahora admite favoritos, colecciones y carátulas personalizadas para cualquier juego.
- Compara las versiones local y en la nube de la ranura 1 por fecha, dispositivo y vista previa. Restaura una copia en una ranura libre.
- Elige el perfil táctil desde la ficha del juego o la pausa. Halo 2 permite apuntar y disparar con un dedo. Burnout 3 ofrece volante o flechas, pedales y giroscopio.
- Correcciones gráficas en Halo 2, Area 51, Republic Commando, Max Payne 2 y Midtown Madness 3. Mejor actualización de texturas y compatibilidad con más secciones de XBE.
- Crea un informe local desde la ficha del juego o la pausa con el controlador Vulkan, los ajustes y las métricas disponibles.

[Notas completas de la versión 3.1.1 (inglés)](https://github.com/Wannamingo/BoxForever/releases/tag/boxforever-v3.1.1#english)

## Funciones introducidas en BoxForever 3.0.0

- **Partidas guardadas en la nube.** Sincroniza la ranura 1 entre dispositivos con Google Drive o Yandex Disk. Elige una carpeta, crea subcarpetas y consulta las copias por juego, fecha y vista previa.
- **Transferencia de partidas.** Exporta el progreso de Xbox, las ranuras seleccionadas y los ajustes de cada juego en un ZIP. Comparte las ranuras desde Android y cambia el nombre de las ranuras manuales o protégelas.
- **Biblioteca y menú de pausa.** Busca juegos, inícialos y carga partidas mientras se escanea la biblioteca. Las acciones principales aparecen en la primera pantalla de pausa. El buscador de ajustes lleva directamente al control correspondiente.
- **Imágenes y ajustes por juego.** Abre imágenes Xbox DVD CHD desde la microSD, crea accesos directos de Android, instala DLC, aplica parches xdelta y usa paquetes de texturas HD. Ajusta la escala de 0,5× a 4× en pasos de 0,25× y elige 64 o 128 MiB de memoria Xbox.
- **Compatibilidad.** Se corrigió el bloqueo de *XIII* tras el logotipo de Ubisoft y los destellos grandes y huecos blancos en el follaje en las escenas probadas de *Psychonauts* con el controlador Mali-G57 r40p0 del sistema.

[Notas completas de la versión 3.0.0 (inglés)](https://github.com/Wannamingo/BoxForever/releases/tag/boxforever-v3.0.0#english)

## Funciones introducidas en BoxForever 2.0.0

- **CCI en microSD.** Abre directamente imágenes de un solo archivo o divididas en varias partes.
- **Repetición de vídeo y lupa.** Guarda repeticiones como MP4 a 720p y 30 FPS con el audio del juego. Mantén pulsados Select + R3 para ampliar la imagen 2× y desplázala con el stick izquierdo.
- **Ajustes por juego.** Elige el controlador Vulkan, configura el giroscopio para conducir o apuntar y calibra la pistola de luz táctil.
- **Mods y trucos sin conexión.** Elige qué paquete aporta un archivo en conflicto, usa los 964 trainers ETM incluidos, importa trainers XBTF o crea tus propias reglas.
- **Compatibilidad.** Se corrigieron los fotogramas incompletos y la corrupción de la caché en *Kung Fu Chaos*, así como el renderizado de edificios lejanos en *Crazy Taxi 3* con Adreno 730 y Qualcomm 0615.60. Los mods de 60/120 FPS de *Forza Motorsport* son compatibles con Title Update 0x301.
- **Funciones experimentales.** Asistente de Insignia / Xbox Live y controlador opcional Unified 0.5.15 G52 Index Arena. El inicio de sesión de Insignia y las partidas en línea siguen pendientes de verificación. Unified requiere Android 12 o posterior.

[Cambios y resultados de las pruebas (inglés)](releases/2.0.0.md#english)

## Instalación

1. Descarga el APK firmado. La versión 3.1.2 usa el paquete `io.github.wannamingo.boxforever`, por lo que Android la instala por separado de la versión pública 2.0.0. Conserva la instalación anterior hasta transferir y comprobar los datos que necesites. Las actualizaciones con el mismo identificador mantienen los datos de la aplicación.
2. En la biblioteca, selecciona la carpeta que contiene tus imágenes ISO, XISO, CCI, CHD o CSO. También puedes iniciar juegos desde carpetas con `default.xbe`.
3. Selecciona un controlador general en Ajustes o uno específico en la ficha del juego. Opciones disponibles: Vulkan del sistema, MaliSX2 0.6.1, Unified 0.5.1, Unified 0.5.15 experimental e importación desde ZIP.

La repetición de vídeo necesita Android 10 y codificación H.264 por hardware. Para iniciar la versión 3.1.2 desde ES-DE, usa un perfil que apunte al paquete `io.github.wannamingo.boxforever`. [Configuraciones de ES-DE](https://github.com/Wannamingo/es-de-android-custom-systems)

## Compatibilidad

BoxForever es compatible con ANBERNIC RG477M (Mali-G615), RG476H (Mali-G57), RG Vita Pro y RG Rotate (Mali-G52). La compatibilidad varía según el juego, el dispositivo y el controlador. [Juegos probados (inglés)](docs/COMPATIBILITY.en.md) · [Ajustes y datos de los juegos](docs/GAME_DETAILS.md)

## Compilación y código fuente

El código de la versión 3.1.2 está en la etiqueta `boxforever-v3.1.2` y en un ZIP en la página de la versión. Para compilarlo, descarga el repositorio con el submódulo FEX e instala las dependencias nativas de la guía. [Guía de compilación para Android (inglés)](https://github.com/Wannamingo/BoxForever/blob/boxforever-v3.1.2/android/README.md)

## Licencia y créditos

hakuX es software libre bajo **GPLv3 o posterior**. El fork de FEX y la APU basada en xemu conservan sus créditos y licencias. BoxForever no está afiliado a Microsoft ni a ANBERNIC. No se distribuyen juegos, BIOS, imágenes de disco duro, datos de usuario ni claves privadas de firma. [COPYING](COPYING) · [LICENSE](LICENSE) · [Licencias](licenses/) · [Proyecto hakuX](https://github.com/rfandango/hakuX)

## Historial del proyecto

Consulta las versiones anteriores, las mediciones de rendimiento y las pruebas de compatibilidad. [Historial en inglés](README.en.md#project-history) · [Historial en ruso](README.md#история-проекта)
