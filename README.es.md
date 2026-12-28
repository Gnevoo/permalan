<p align="center"><img src="docs/logo.png" width="128" alt="PermaLAN logo"></p>

# PermaLAN

[![Minecraft 1.12.2 – 26.4.1](https://img.shields.io/badge/Minecraft-1.12.2%20%E2%80%93%2026.4.1-62B47A)](https://github.com/Gnevoo/permalan/releases) [![Fabric | NeoForge | Forge](https://img.shields.io/badge/loader-Fabric%20%7C%20NeoForge%20%7C%20Forge-DBD0B4)](https://github.com/Gnevoo/permalan/releases) [![License: MIT](https://img.shields.io/badge/license-MIT-blue)](LICENSE) [![Ko-fi](https://img.shields.io/badge/Ko--fi-support-FF5E5B?logo=ko-fi&logoColor=white)](https://ko-fi.com/lxgnzlz05) [![Discord](https://img.shields.io/badge/Discord-lex05-5865F2?logo=discord&logoColor=white)](https://discord.com/users/461604931489628164)

> Un mundo de un jugador que sigue en marcha con tus amigos: lo aloja quien esté jugando y se guarda en tu propia nube.

**English:** [README.md](README.md)

### 🎬 Vídeo tutorial (por Keizerr)

<p align="center"><a href="https://youtu.be/aA5oSoUKj8o"><img src="https://img.youtube.com/vi/aA5oSoUKj8o/maxresdefault.jpg" width="560" alt="Vídeo tutorial de PermaLAN"></a></p>

## Por qué

Montar un servidor de Minecraft para unos amigos suele implicar alquilar un host, abrir puertos o, como mínimo, intercambiar direcciones IP cada vez que cambia la conexión de alguien. PermaLAN convierte un mundo normal de un jugador o de LAN en un **mundo permanente** guardado en tu propia nube. Lo aloja quien esté jugando y, cuando el anfitrión se va, otro jugador conectado toma el relevo. No hay servidor que alquilar ni IPs que intercambiar: tus amigos se unen con un único código de invitación.

## PermaLAN y Hopline

Desde la 1.3.0, la parte de red de PermaLAN vive en su propio mod: [Hopline](https://github.com/Gnevoo/hopline) (LGPL-3.0 © Gnevoo). Hopline es jugar con tus amigos con un clic mientras el anfitrión está conectado, sin cuentas ni nube: LAN, UPnP, perforación P2P (KCP + SecureChannel cifrado), relay compatible con iroh como respaldo, peticiones de unión por relay y ntfy, Simple Voice Chat por P2P, `/ping` en vivo, avisos de mods en conflicto e invitaciones `hop1:` gestionadas en Conexión directa y la lista de servidores. Usa **PermaLAN** si quieres un mundo que siga conectado en tu propia nube; usa **Hopline** solo si te basta jugar con un clic con tus amigos. Hopline viene dentro del jar de PermaLAN, así que no tienes que instalarlo. La excepción es Forge 1.17.1 y anteriores, que no puede cargar un mod desde dentro de otro: ahí instala Hopline junto a PermaLAN, o el cargador mostrará su pantalla de dependencia que falta.

**Actualizar:** desde la 1.3.13 Hopline viene dentro del jar (salvo en Forge 1.17.1 y anteriores). Si ya tienes Hopline en `mods`, bórralo: en Forge y NeoForge el juego usa esa copia aunque sea más antigua, y entonces dice que PermaLAN necesita un Hopline más nuevo. Todo lo guardado en la 1.2.x se conserva y se lee en su sitio: cuentas, mundos y sus vínculos, copias de seguridad, datos en la nube e invitaciones `permalan1:` que ya estén en la lista de servidores. Las contraseñas de invitados se copian a `hopline/keys` en el primer arranque, así que conserva la carpeta `permalan/` antigua. Todos los del grupo deberían actualizar a la 1.3.0: las versiones anteriores no pueden usar el nuevo relay de EE. UU.

## Capturas

<table>
<tr>
<td align="center" width="50%"><img src="docs/screenshots/01-two-players.jpg" alt="Dos jugadores en el mismo mundo permanente"><br><sub>Dos jugadores en el mismo mundo permanente</sub></td>
<td align="center" width="50%"><img src="docs/screenshots/02-permalan-panel.jpg" alt="El panel de PermaLAN del anfitrión, con un amigo conectado"><br><sub>El panel de PermaLAN del anfitrión, con un amigo conectado</sub></td>
</tr>
<tr>
<td align="center" width="50%"><img src="docs/screenshots/07-downloading.jpg" alt="Entrar sin nadie conectado: el mundo se descarga de tu nube"><br><sub>Entrar sin nadie conectado: el mundo se descarga de tu nube</sub></td>
<td align="center" width="50%"><img src="docs/screenshots/08-uploading.jpg" alt="El anfitrión sale: el mundo se guarda en la nube"><br><sub>El anfitrión sale: el mundo se guarda en la nube</sub></td>
</tr>
<tr>
<td align="center" width="50%"><img src="docs/screenshots/09-host-leaves.jpg" alt="El anfitrión sale mientras un amigo sigue jugando"><br><sub>El anfitrión sale mientras un amigo sigue jugando</sub></td>
<td align="center" width="50%"><img src="docs/screenshots/10-new-host.jpg" alt="El amigo toma el relevo como nuevo anfitrión"><br><sub>El amigo toma el relevo como nuevo anfitrión</sub></td>
</tr>
<tr>
<td align="center" width="50%"><img src="docs/screenshots/05-server-list.jpg" alt="El mundo en la lista de servidores, con su mensaje e icono"><br><sub>El mundo en la lista de servidores, con su mensaje e icono</sub></td>
<td align="center" width="50%"><img src="docs/screenshots/04-world-settings-appearance.jpg" alt="Ajustes del mundo: mensaje e icono personalizados"><br><sub>Ajustes del mundo: mensaje e icono personalizados</sub></td>
</tr>
</table>

## Características

- ☁️ **Tu nube, no la nuestra.** El mundo vive en tu propio Google Drive, en Dropbox o en cualquier bucket compatible con S3, como Cloudflare R2, y sus archivos van directamente entre tu PC y esa nube. Ningún servidor central guarda tu mundo.
- 🔁 **Relevo automático.** Cuando el anfitrión se va, el mundo se sube y a otro jugador conectado se le ofrece «¿Seguir jugando?» y pasa a ser el nuevo anfitrión.
- 🔗 **Códigos de invitación en lugar de IPs.** El anfitrión comparte un código que empieza por `permalan1:`. Los amigos lo pegan en **Multijugador → Conexión directa** o **Añadir servidor**. Los mundos permanentes salen de la lista de un jugador y aparecen en la lista de servidores.
- 📦 **Subidas incrementales.** Solo se suben los chunks que han cambiado, de forma periódica (cada 5, 10 o 15 minutos, ajuste del mundo) y al salir. Los archivos LOD de Distant Horizons y Voxy no se suben.
- 🧮 **Varias nubes por mundo.** Añade más cuentas de nube a un mundo para sumar su espacio libre, o mueve el mundo entero a otra nube; las invitaciones antiguas lo siguen.
- 🛰️ **Conexiones que llegan.** Primero la directa (LAN o UPnP), después P2P con perforación UDP y, si no se abre ninguna ruta directa, un relay cifrado de extremo a extremo (que sigue intentando volver a la directa).
- 🪪 **Identidades estables.** Cada jugador conserva una identidad por mundo: los datos del anfitrión nunca pasan al siguiente anfitrión y las cuentas offline o piratas conservan su inventario.
- 🔐 **Contraseñas de jugador opcionales.** Por mundo, desactivadas de serie y recomendadas cuando el mundo permite cuentas no premium.
- 🎨 **Skins y cabezas de jugador.** Las skins se sincronizan entre jugadores y la lista Tab muestra la cabeza de cada jugador.
- 🧩 **Comprobación de mods.** Antes de entrar o de abrir el mundo, tus mods se comparan con los del mundo; las librerías y los mods de cliente no cuentan, y puedes elegir otros para ignorarlos.
- 🖼️ **Apariencia del servidor.** Dale a tu mundo un MOTD de dos líneas con colores y su propio icono en la lista de servidores.
- 🔑 **Permisos.** Manda el creador del mundo aunque aloje un amigo, y decide quién más tiene el menú, los comandos, `/skin` o los mods.
- ⚙️ **Ajustes del mundo.** Se guardan con el mundo en la nube y los gestionan su creador y quien él permita: modo online/offline, lista blanca, dificultad, modo de juego predeterminado, PvP, comandos para jugadores, intervalo de subida y anfitriones preferidos.
- ⚠️ **Avisos de mods en la pantalla de título.** Consulta las [Notas de compatibilidad](#notas-de-compatibilidad).
- 🗂️ **Copias locales gestionadas.** Cuando una descarga sustituye tu copia local (o PermaLAN guarda progreso sin subir o quita mods), la copia anterior va a **Copias de PermaLAN** (en Un jugador o en el menú PermaLAN dentro del juego): recupérala como mundo de Un jugador, consérvala, bórrala o deja que se borre sola a los 15 días (de 7 a 90, o nunca).

## Cómo funciona

```mermaid
flowchart LR
    A["El anfitrión juega"] --> B["Subida del mundo a la nube"]
    B --> C["El anfitrión se va"]
    C --> D["A otro jugador conectado se le ofrece<br/>seguir jugando y toma el relevo"]
    D --> A
    E["Los amigos se unen con el código de invitación"] --> A
```

El mundo lo aloja quien esté jugando. Mientras se juega, el mundo se sube de forma incremental a la carpeta de la nube (de forma periódica y al salir). Cuando el anfitrión se va y termina la última subida, a los jugadores que siguen conectados se les ofrece seguir jugando y uno de ellos pasa a ser el nuevo anfitrión. Los amigos se pueden unir en cualquier momento pegando el código de invitación en el juego.

Un mundo puede repartir sus datos entre varias nubes, y los jugadores se conectan directamente con el anfitrión siempre que la red lo permite, o a través de un relay si no. La [wiki](https://github.com/Gnevoo/permalan/wiki/How-It-Works) explica la arquitectura.

## Comparación con mods parecidos

Hay otros mods que guardan un mundo en la nube o permiten que los amigos se turnen para alojarlo. En resumen:

| | **PermaLAN** | SharedWorld | HostHop | Share World / World Sync | Mods de guardado en la nube ¹ |
|---|---|---|---|---|---|
| Necesita un servidor del autor del mod | **No** | Sí | Sí | No | No |
| El mundo se guarda en tu propia nube | **Sí** (Dropbox, Google Drive, S3/R2) | Google Drive o S3 | Google Drive | Google Drive, WebDAV | Sí |
| Impide que dos jugadores alojen a la vez | **Sí**, con un bloqueo atómico en tu propio almacenamiento | Sí, mediante su servidor | Sí, mediante su servidor | No | No |
| Permiso de Google Drive | **Solo los archivos que crea** | Carpeta de datos de la app | Solo los archivos que crea | Todo el Drive | Depende |
| Funciona con cuentas no premium | **Sí** (contraseñas opcionales) | No | — | — | — |

¹ Game Sync, Google Drive Resync, Recrive, Mat's Cloud Saves: sincronizan una partida entre tus propios PCs, pero no alojan ni coordinan jugadores. «—» significa que no está documentado. Más detalle en la [wiki](https://github.com/Gnevoo/permalan/wiki/Comparison).

## Documentación

La [wiki](https://github.com/Gnevoo/permalan/wiki) explica a fondo cómo funciona PermaLAN: proveedores de nube, rutas de conexión, el bloqueo del anfitrión y el relevo, el formato de almacenamiento y las copias de seguridad.

## Requisitos

- **Minecraft Java Edition** 1.12.2, 1.13.2 (Forge), 1.14.4, 1.15.2, 1.16.5, 1.17.1, 1.18.2, 1.19.2, 1.19.4 o 1.20.1 (Fabric, Forge), 1.20.4 (Fabric), 1.20.6, 1.21.1, 1.21.4, 1.21.5, 1.21.8, 1.21.10, 1.21.11, 26.1.2, 26.2, 26.3, 26.4 o 26.4.1
- **Fabric** (Fabric API, Fabric Language Kotlin, Fabric Loader 0.16 o superior), **NeoForge** (con Kotlin for Forge) o **Forge** (en la 1.20.1 con Kotlin for Forge 4.13 o posterior; en la 1.14.4 con [MixinBootstrap](https://modrinth.com/mod/mixinbootstrap); en la 1.12.2 con [MixinBooter](https://modrinth.com/mod/mixinbooter) 10.7 o posterior)
- **Java 8** de 1.12.2 a 1.16.5, **Java 16** para 1.17.1, **Java 17** de 1.18.2 a 1.20.4, **Java 21** para 1.20.6 y 1.21.x, **Java 25** para 26.x (normalmente lo trae el launcher)
- Hopline 1.3.0 o posterior, solo en Forge 1.17.1 y anteriores: en las demás viene dentro de PermaLAN
- Todos los jugadores necesitan el mod y la misma versión de Minecraft: un mundo solo se abre con la versión con la que se guardó
- Una cuenta de Google Drive (con un clic; también se puede usar un puente con Apps Script), una de Dropbox o un bucket compatible con S3 (Cloudflare R2, Backblaze B2, MinIO…)

## Primeros pasos

1. **Instala PermaLAN** en el juego de todos los jugadores: descarga los jars de tu cargador de [Modrinth](https://modrinth.com/mod/permalan), [CurseForge](https://www.curseforge.com/minecraft/mc-mods/permalan) o [Releases](https://github.com/Gnevoo/permalan/releases) (en Forge 1.17.1 y anteriores, también [Hopline](https://github.com/Gnevoo/hopline)) y ponlos en la carpeta `mods`.
2. **Abre un mundo de un jugador a LAN** (Un jugador → Abrir a LAN).
3. **Acepta «Make permanent»** («Hacer permanente») cuando te lo pregunte.
4. **Elige tu nube** — Dropbox, Google Drive o S3/R2 — y conecta tu cuenta.
5. **Comparte la invitación** cuando termine la primera subida: el código de invitación empieza por `permalan1:`. Tus amigos lo pegan en **Multijugador → Conexión directa** o **Añadir servidor**.

Guía paso a paso con capturas: [docs/GUIA.md](docs/GUIA.md).

## Rutas de conexión

Un invitado prueba estas rutas en orden y usa la primera que funcione:

| # | Ruta | Qué intenta |
|---|---|---|
| 1 | **Directa** | Misma red local (LAN) o un puerto abierto en el router del anfitrión (UPnP); se prueban las dos a la vez |
| 2 | **P2P** | Perforación UDP (UDP hole punching); la petición de unión va cifrada por el relay del anfitrión, por ntfy o por la carpeta de la nube. Si no se abre ninguna ruta directa, la partida va por un relay (cifrada de extremo a extremo, más lenta) y sigue intentando pasar a una ruta directa |

## Notas de compatibilidad

- **Comprobación de mods.** Antes de que alguien entre o abra el mundo, sus mods se comparan con los del mundo. Las librerías (Fabric API, Kotlin, Architectury…), los mods que van dentro de otros y los mods de cliente (minimapas, shaders, HUD…) nunca tienen que coincidir. Si aceptas una diferencia con **Continuar igualmente**, no se vuelve a preguntar.
- **Mods ignorados.** En **Ajustes del mundo → Juego → Mods ignorados**, quien lleva el mundo elige qué otros mods no se comprueban. Los marcados con **⚠ Toca el mundo** añaden bloques, objetos, criaturas o terreno: si alguien abre el mundo sin ellos, todo eso se borra para siempre, así que PermaLAN te pide que lo confirmes.
- **Conseguir los mods que faltan.** Si te faltan mods de un mundo, o tienes otras versiones, PermaLAN te ofrece descargar los mismos archivos que usa su creador. Vienen de Modrinth, o de la nube del mundo si el creador los subió en **Ajustes del mundo → Juego → Mods para amigos**. Ves la lista antes de descargar nada, y Hopline puede deshacer el cambio.
- **Mods que no necesitas.** También avisa de otros mods que abren el mundo a otros jugadores — **Custom LAN**, **LAN World Plug-n-Play**, **World Host** y **Essential** — porque con PermaLAN sobran.
- **Simple Voice Chat y Plasmo Voice.** Compatibles por cualquier vía de conexión (con Hopline 1.1.2 o posterior). Si el anfitrión tiene uno de ellos, la voz viaja dentro de la sesión P2P cifrada (directa o por relay), y por UPnP también se abre su puerto UDP. Instálalo en el anfitrión y en cada invitado que quiera voz.
- **Distant Horizons y Voxy.** Los LOD no se suben a la nube. Cada jugador conserva los suyos para un mundo permanente, tanto si entra como si lo aloja, en `permalan-cache/<mundo>/lod` (Distant Horizons 2.3 o posterior).
- **Mods de menú** que sustituyen las pantallas de Un jugador/Multijugador (p. ej. **Dreams Menu**) funcionan: los mundos permanentes no salen en Un jugador, las invitaciones siguen ocultas y la conexión pasa por PermaLAN.

## Propiedades del sistema JVM

Para pruebas y redes poco habituales, PermaLAN lee estas propiedades del sistema Java (añádelas a los argumentos de la JVM de la instancia):

| Propiedad (ejemplo) | Efecto |
|---|---|
| `-Dhopline.transports=upnp,p2p` | Un invitado que se une solo prueba estos tipos de transporte. |
| `-Dhopline.host.transports=p2p` | Un anfitrión solo publica estos tipos de transporte. |
| `-Dpermalan.uploadIntervalSeconds=60` | Subida periódica cada N segundos (mínimo 30). |
| `-Dhopline.ntfy.base=https://ntfy.example.org` | Usa tu propio servidor ntfy para la señalización P2P. |
| `-Dhopline.relays=https://relay.example.org` | Usa tus propios [relays de iroh](https://github.com/n0-computer/iroh/tree/main/iroh-relay) (separados por comas) en lugar de los incluidos; `off` desactiva el relay. |
| `-Dhopline.relay.token=...` | Token de acceso para un relay que lo pida. |
| `-Dhopline.p2p.relayOnly=true` | Un invitado se salta todas las rutas directas y juega por el relay (para pruebas). |

## Compilar desde el código fuente

Para compilar PermaLAN hace falta tener Hopline en Maven (su versión está fijada en `gradle/libs.versions.toml`). Clona Hopline junto a PermaLAN y publícalo en tu Maven local con JDK 25:

```sh
git clone https://github.com/Gnevoo/hopline.git
cd hopline
./gradlew publishToMavenLocal
```

Después, compila PermaLAN:

```sh
git clone https://github.com/Gnevoo/permalan.git
cd permalan
./gradlew build
```

Para Forge 1.18.2, 1.19.2 y 1.19.4, publica Hopline con `bash ../permalan/.github/gradle/hopline.sh 1.18.2-forge 1.19.2-forge 1.19.4-forge` desde su carpeta: ahí PermaLAN también necesita el jar que descargan los jugadores.

Como alternativa, pasa `-Phopline.repo=<url o ruta de Maven>` al build de PermaLAN en lugar de publicar Hopline en el Maven local. Los jars de cada versión de Minecraft soportada quedan en `build/libs/<versión>/`.

## Notas de seguridad

- **Una invitación es una llave.** Da acceso de lectura, escritura y borrado a la carpeta del mundo en la nube; no a otros archivos, pero sí a todo el mundo. Compártela solo con gente de confianza.
- **Mejor una cuenta en la nube solo para esto.** Lo ideal es usar una cuenta de nube creada únicamente para PermaLAN.
- **Tu mundo nunca pasa sin cifrar por un servidor nuestro, y no hay telemetría.** PermaLAN habla con tu nube, con servidores STUN públicos, con relays (los públicos de n0 y los propios del proyecto en Europa y EE. UU., que solo ven tráfico cifrado), de forma opcional con ntfy.sh (con el contenido cifrado) y con GitHub para buscar actualizaciones. Con Google Drive en un clic, un pequeño servicio del proyecto completa el inicio de sesión y renueva el acceso; los archivos del mundo nunca pasan por él ([política de privacidad](https://permalan.gnevoo.es/privacy)). Detalles en la [wiki](https://github.com/Gnevoo/permalan/wiki/Security-and-Privacy).
- **Comprobación de actualizaciones.** Una vez al día, PermaLAN (a través del comprobador de Hopline) pregunta a GitHub Releases si existe una versión más nueva de PermaLAN o de Hopline, y si la hay muestra un aviso con los botones Ver novedades, Página de Modrinth e Ignorar esta versión. Solo se envía esa petición: ninguna cuenta, mundo, invitación ni dato de uso. Desactívala en los ajustes del mundo (pestaña Nube, se aplica a todos los mundos) o inicia con `-Dhopline.updateCheck=false`.

## Cómo se ha hecho PermaLAN

Aproximadamente el 90 % del código de PermaLAN se ha escrito con IA. Sin ella, este proyecto nunca habría visto la luz: no tengo tanto tiempo libre. Yo he diseñado la arquitectura del mod desde cero y la IA ha sido mi implementadora. Gracias a ello se ha podido resolver un problema con el que miles de jugadores nos hemos encontrado siempre que queríamos jugar con unos amigos sin presupuesto para pagar un hosting, y que hoy por fin tiene solución.

El mod ha sido probado a fondo por mí, por mi grupo de amigos y con pruebas automatizadas con IA. Es seguro de usar.

## Apoya el proyecto

PermaLAN es gratuito y de código abierto. Si te ahorra pagar un servidor, puedes invitarme a un café en [Ko-fi](https://ko-fi.com/lxgnzlz05). ¡Gracias!

Dudas, fallos o ideas: abre una [issue](https://github.com/Gnevoo/permalan/issues) o entra en el [servidor de Discord](https://discord.gg/bYCJXYBxtj) para ayuda, novedades y versiones beta.

## Agradecimientos

- **[iroh](https://github.com/n0-computer/iroh)**, de n0 (MIT/Apache-2.0, ahora en Hopline): el cliente de relay de PermaLAN es una reimplementación en Kotlin del protocolo de relay de iroh y, por defecto, usa los relays públicos gratuitos de n0 junto con los propios del proyecto. Los de n0 son para uso aficionado y tienen límite de velocidad (alrededor de 1 Mbit/s por jugador), así que PermaLAN solo los usa cuando no funciona ninguna ruta directa. Si jugáis mucho a través de ellos, plantéate [montar tu propio relay](https://github.com/n0-computer/iroh/tree/main/iroh-relay).
- **[BLAKE3](https://github.com/BLAKE3-team/BLAKE3)** (CC0/Apache-2.0, ahora en Hopline): el saludo con el relay usa una pequeña implementación de BLAKE3 basada en la de referencia.
- **[P2PClient](https://github.com/Tyuanfang/P2PClient)** (MIT, ahora en Hopline): inspiró el diseño del relay de respaldo; no se copió código.

Las licencias completas están en [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## Licencia

PermaLAN se publica bajo la [GNU LGPL, versión 3](LICENSE) © 2026 **Gnevoo**. Puedes usarlo, modificarlo y redistribuirlo (también en modpacks). Si publicas una versión modificada, da crédito a Gnevoo como indica [NOTICE.md](NOTICE.md), señala tus cambios y comparte su código fuente con la misma licencia. Enlaza también, por favor, el [servidor de Discord](https://discord.gg/bYCJXYBxtj). Las versiones hasta la 1.3.11 se publicaron con licencia MIT.

