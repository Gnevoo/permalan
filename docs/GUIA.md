# Guía rápida de PermaLAN

Esta guía es para amigos que solo quieren jugar: explica paso a paso cómo instalar el mod, crear el mundo compartido, invitar a los demás y resolver los problemas más habituales.

## 1. Instalar el mod

1. Usad todos la misma versión de **Minecraft Java**: 1.8.9, 1.9.4, 1.10.2, 1.11.2, 1.12.2, 1.13.2, 1.14.4, 1.15.2, 1.16.5, 1.17.1, 1.18.2, 1.19.2, 1.19.4, 1.20.1, 1.20.4 (Fabric), 1.20.6, 1.21.1, 1.21.4, 1.21.5, 1.21.8, 1.21.10, 1.21.11, 26.1.2, 26.2, 26.3, 26.4 o 26.4.1. Un mundo compartido solo se abre con la versión con la que se guardó.
2. Instala el cargador de mods que uséis el grupo:
   - **Fabric**: Fabric Loader, **Fabric API**, **Fabric Language Kotlin** y **Hopline**.
   - **NeoForge** (de la 1.20.6 a la 26.4.1): **Kotlin for Forge** y **Hopline**.
   - **Forge** (1.8.9, 1.9.4, 1.10.2, 1.11.2, 1.12.2, 1.13.2, 1.14.4, 1.15.2, 1.16.5, 1.17.1, 1.18.2, 1.19.2, 1.19.4 y 1.20.1): **Hopline**, en la 1.20.1 también **Kotlin for Forge**, en la 1.14.4 también **MixinBootstrap** y en la 1.12.2 también **MixinBooter** (de la 1.8.9 a la 1.11.2, la versión 12.7 exactamente).
3. Descarga **PermaLAN** y **Hopline** para tu versión y tu cargador, y pon los archivos `.jar` en la carpeta `mods` de tu Minecraft.

Todos los amigos deben tener PermaLAN y los mismos mods instalados.

## 2. Crear el mundo y conectar la nube

1. Entra en un mundo de un jugador (nuevo o existente) y ejecuta `/permalan enable` (o haz clic en el enlace que deja PermaLAN en el chat al entrar), o abre el mundo a la LAN.
2. Aparece el asistente de PermaLAN. Elige dónde guardar el mundo:
   - **Google Drive**: lo más rápido, un minuto. Sigue [Google Drive paso a paso](#google-drive-paso-a-paso).
   - **Dropbox**: sigue [Dropbox paso a paso](#dropbox-paso-a-paso).
   - **S3 / R2**: para quien ya tenga un bucket (Cloudflare R2, Backblaze B2, MinIO…). Está explicado en la [wiki](https://github.com/Gnevoo/permalan/wiki/Cloud-Providers).
3. Espera a que termine la primera subida del mundo a la nube. Verás un indicador pequeñito arriba a la derecha.

### Google Drive paso a paso

Solo quien crea el mundo tiene que hacer esto.

1. En el asistente, elige **Google Drive** y después **Un clic (recomendada)**.
2. Pulsa **Iniciar sesión con Google**. Se abre el navegador.
3. Elige la cuenta de Google donde quieres guardar el mundo y acepta el permiso. PermaLAN solo puede ver los archivos que crea él mismo, nunca el resto de tu Drive.
4. Cuando el navegador te lo diga, cierra la pestaña y vuelve a Minecraft. Debe poner **Conectado**.

Ya está: no hay que copiar ningún script. Tus amigos entran con la invitación, sin iniciar sesión en Google.

> Con «Un clic», la invitación da acceso a todos los mundos de PermaLAN que tengas en ese Drive. Pásala solo a gente de confianza.

**Si algo falla:**
- **No se abre el navegador o se queda en «Esperando al navegador…»:** cancela y vuelve a pulsar **Iniciar sesión con Google**.
- **Dice que no se concedió el permiso:** inténtalo otra vez y, en la página de Google, permite el acceso.
- **Dice que el servicio de inicio de sesión no responde:** prueba más tarde o usa el método avanzado, que no depende de él.

#### Otras formas de usar Google Drive

- **Cada amigo con su cuenta (la más segura):** la invitación no lleva ninguna clave y puedes añadir o quitar amigos por su correo. A cambio, cada amigo inicia sesión en Google y marca los archivos del mundo una vez. Está explicada en la [wiki](https://github.com/Gnevoo/permalan/wiki/Google-Drive).
- **Apps Script (avanzada):** creas tu propio script en Google y no usas el servicio de inicio de sesión de PermaLAN. Son unos 4 minutos y las subidas van más lentas. Los pasos están justo debajo.

### Google Drive con Apps Script (avanzado)

**Solo hace falta si no quieres usar «Un clic».** Los botones **Abrir Apps Script** y **Copiar script** solo aparecen si en el asistente eliges **Google Drive → Apps Script (avanzada)**.

Lo que tienes que pulsar está marcado en rojo en las capturas.

**1. Abre Apps Script.** En el asistente, pulsa **Abrir Apps Script**. Se abre un proyecto nuevo y vacío (*Proyecto sin título*) con la cuenta de Google donde quieres guardar el mundo.

**2. Pega el script y guárdalo.** En el asistente, pulsa **Copiar script**. En Apps Script, comprueba que a la izquierda está seleccionado el archivo **Código.gs** (no appsscript.json), haz clic en el código, selecciona todo con **Ctrl+A**, pega con **Ctrl+V** y guarda con **Ctrl+S** o con el icono del disquete. Mientras avise de que hay cambios sin guardar, no está guardado. **Comprobación:** arriba, en el desplegable de funciones, debe poner **autorizar**. Si pone **myFunction**, el script no se ha pegado en Código.gs o no se ha guardado: repite este paso.

![Guardar el script](img/google/es/02-guardar.png)

**3. Muestra el manifiesto.** Pulsa el engranaje (**Configuración del proyecto**) en la barra izquierda y marca **Mostrar el archivo de manifiesto "appsscript.json" en el editor**.

![Mostrar appsscript.json](img/google/es/03-ajustes.png)

**4. Pega el manifiesto.** Vuelve al editor (el icono `<>`) y abre **appsscript.json**. En el asistente, pulsa **Copiar ajustes**. En Apps Script, selecciona todo con **Ctrl+A**, pega con **Ctrl+V** y guarda con **Ctrl+S**. Así se activa solo la API de Drive. Al guardar, en **Servicios** aparece **Drive**.

![Pegar appsscript.json](img/google/es/04-manifiesto.png)

**5. Autoriza.** Abre **Código.gs**. En el desplegable de arriba debe poner **autorizar**. Pulsa **Ejecutar**.

![Ejecutar autorizar](img/google/es/05-ejecutar.png)

Google pide permiso. Pulsa **Revisar permisos**.

![Revisar permisos](img/google/es/06-revisar-permisos.png)

Se abre una ventana aparte. Si te pide elegir cuenta, elige la misma. Saldrá el aviso *Google no ha verificado esta aplicación*. Es normal: la «app» es tu propio script. Pulsa el enlace pequeño **Ir a Proyecto sin título (no segura)**, dentro del recuadro rojo. No pulses *Volver a lugar seguro*.

![Aviso de app no verificada](img/google/es/07-no-verificada.png)

En la siguiente pantalla, baja y marca **Seleccionar todo**...

![Seleccionar todo](img/google/es/08-acceso.png)

...y pulsa **Continuar**.

![Continuar](img/google/es/09-continuar.png)

La ventana se cierra. Abajo, en *Registro de ejecución*, debe salir **Carpeta PermaLAN lista** y *Se ha completado la ejecución*.

![Registro de ejecución](img/google/es/10-registro.png)

**6. Publica la aplicación web.** Arriba a la derecha, pulsa **Implementar → Nueva implementación**.

![Implementar, Nueva implementación](img/google/es/11-implementar.png)

Comprueba que **Quién tiene acceso** pone **Cualquier usuario**. Si pone otra cosa, el mod no podrá conectar. Luego pulsa **Implementar**.

![Nueva implementación](img/google/es/12-nueva-implementacion.png)

**7. Copia la URL.** En **Aplicación web → URL**, pulsa **Copiar**. Esa dirección termina en `/exec`. Pégala en el asistente del mod y pulsa **Conectar**.

![Copiar la URL /exec](img/google/es/13-url.png)

> La URL `/exec` es como una llave de tu carpeta PermaLAN: compártela solo dentro de la invitación del mundo, nunca en público.

### Dropbox paso a paso

1. En el juego, pulsa **Abrir consola de Dropbox** e inicia sesión.
2. En **Crear aplicación** marca **Acceso limitado**, luego **Carpeta de aplicación**, ponle un nombre y pulsa **Crear aplicación**.

   ![Crear aplicación](img/dropbox/01-crear.png)
3. Pestaña **Permisos**: marca `files.content.write` y `files.content.read` y pulsa **Guardar cambios**.

   ![Permisos](img/dropbox/02-permisos.png)
4. Pestaña **Configuración** → **OAuth2**: pulsa **Copiar URI** en el juego, pégala en **Redirigir URI** y pulsa **Añadir**. Deja **Permitir clientes públicos** activado.

   ![URI de redirección](img/dropbox/03-redireccion.png)
5. En **Credenciales**, copia la **Clave de la aplicación** (el secreto no hace falta: no lo compartas).

   ![Clave de la aplicación](img/dropbox/04-clave.png)
6. Pega la clave en el juego y pulsa **Conectar**. En el navegador, Dropbox avisa de «desarrollador desconocido» (eres tú): **Continuar**.

   ![Aviso](img/dropbox/05-aviso.png)
7. Pulsa **Permitir** y vuelve al juego.

   ![Permitir](img/dropbox/06-permitir.png)

## 3. Copiar la invitación

Cuando el mundo ya está en la nube, en el chat aparece un mensaje con el botón **Copiar invitación** (también puedes usar `/permalan invite` o el menú **PermaLAN** de la pausa). Pulsa el botón y pasa el texto copiado a tus amigos por el medio que queráis (Discord, WhatsApp…).

La invitación funciona como una contraseña: es el acceso a vuestra nube. **Pásala solo a amigos de confianza y no la publiques en ningún sitio.**

## 4. Cómo entra un amigo

1. Tu amigo abre Minecraft con PermaLAN instalado.
2. Va a **Multijugador → Unirse por PermaLAN**.
3. Pega la invitación que le pasaste y pulsa **Conectar**.
4. El mod lee el estado del mundo:
   - Si tú estás jugando y alojas el mundo, se conecta directamente contigo.
   - Si nadie está alojando, descarga el mundo de la nube, lo abre y pasa a ser él el maestro.
   - Si otro amigo está abriéndolo en ese momento, espera unos segundos y se conecta solo.

## 5. Qué pasa cuando el maestro se va

El maestro es quien tiene el mundo abierto en ese momento. Cuando sale del mundo o cierra el juego:

1. Su partida guarda el mundo en la nube y se desconecta.
2. Los demás ven la pantalla **«El maestro se ha desconectado»** con la pregunta **¿Quieres seguir jugando?**
3. Quien pulse **Sí, seguir** entra en el sorteo para ser el nuevo maestro:
   - Primero se eligen los **anfitriones preferidos** que hayáis puesto en los ajustes del mundo, en ese orden.
   - Si no hay ninguno conectado, se elige uno al azar entre los que han dicho que sí.
4. El elegido abre el mundo automáticamente (verás «Te toca ser el maestro: abriendo el mundo…») y los demás se reconectan solos (verás «Esperando a que … abra el mundo…»).
5. Si nadie pulsa **Sí, seguir**, el mundo se queda guardado en la nube hasta la próxima vez que alguien entre con la invitación.

## 6. Contraseñas de jugador

Cada mundo puede pedir una contraseña a sus jugadores para que nadie entre con tu nombre. Viene activada por defecto.

- **La primera vez** que entras en un mundo, el mod te pide **crear tu contraseña** (mínimo 4 caracteres, la escribes dos veces).
- Solo la escribes una vez: se queda guardada en tu ordenador y las próximas veces entras sin escribir nada.
- Tu contraseña nunca se envía a la nube; solo se guarda una clave pública en el mundo.
- Si entras a otro mundo, te pedirá crear otra contraseña para ese mundo.
- **¿Olvidé mi contraseña?** En el juego no hay forma de recuperarla: pide al anfitrión del mundo que te la restablezca desde los ajustes del mundo. La próxima vez que entres te pedirá crear una nueva.
- La contraseña se puede desactivar en **Ajustes del mundo**, dentro del menú PermaLAN.

## 7. Skins

PermaLAN trae su propio sistema de skins, activado por defecto y funciona tanto con Minecraft comprado como sin él:

- **Automática**: cada jugador recibe automáticamente la skin de la cuenta premium de Minecraft con su mismo nombre (si existe).
- **A mano**: dentro del mundo, cualquiera puede cambiar su skin con estos comandos:
  - `/skin <nombre>` — usa la skin de la cuenta de Minecraft con ese nombre.
  - `/skin url <dirección> [slim|classic]` — usa una imagen PNG de internet (64x64 o 64x32 píxeles).
  - `/skin reset` — vuelve a tu skin normal.
  - Un administrador puede dar la skin a otro jugador con `/skin set <jugador> <nombre>`.
- Los skins se pueden desactivar o limitar en **Ajustes del mundo**.

## 8. Ajustes del mundo

En el juego, pulsa **Esc** y entra en el botón **PermaLAN** (o usa `/permalan status`). Ahí tienes el estado del mundo: quién es el maestro, cuándo se guardó por última vez, espacio libre en la nube, direcciones y jugadores conectados. Desde ahí se abre **Ajustes del mundo**:

- **Acceso**: *Solo premium* (modo online: solo cuentas oficiales de Minecraft) o *Premium y no premium* (modo offline: también entran jugadores sin cuenta oficial; activad la lista blanca o las contraseñas, porque cualquiera puede usar cualquier nombre).
- **Lista blanca**: solo pueden entrar los nombres que pongáis en la lista.
- **Dificultad**, **Modo de juego inicial**, **PvP** y **Comandos para todos**.
- **Copia en la nube**: cada 5, 10 o 15 minutos (al salir siempre se guarda).
- **Anfitriones preferidos**: el orden en que se elige nuevo maestro cuando el actual se va.
- **Contraseña personal**, **Skins de PermaLAN**, **Skins de cuentas premium** y **/skin para todos**.

Los ajustes se guardan en la nube y los aplica quien aloje el mundo.

### Permisos

El menú, sus ajustes y `/permalan` son del **creador del mundo** (quien lo hizo permanente), aloje él o no: si aloja un amigo, el creador sigue teniendo el botón **PermaLAN** en la pausa, y ese amigo no lo tiene. El creador también tiene siempre los comandos del juego.

En **Ajustes del mundo → Permisos → Permisos de los jugadores** el creador marca lo que puede hacer cada uno:

- **Menú**: el menú y los comandos de PermaLAN.
- **Comandos**: los comandos del juego, como un operador.
- **Skin**: cambiar su propia skin con `/skin`, aunque no esté permitido para todos.
- **Mods**: cambiar qué mods lleva el mundo.

También por el chat: `/permalan perms list`, `/permalan perms grant <jugador> <menu|commands|skin|mods|all>` y `/permalan perms revoke <jugador> <…>`.

- Todos necesitan esta versión: quien aloje con una anterior sigue mandando en todo mientras aloja.
- En los mundos que ya existían, el creador queda registrado la primera vez que entra con esta versión desde el PC donde lo creó. Hasta entonces, todo sigue como antes.
- El creador se reconoce por su PC. Si cambias de ordenador, copia el archivo `config/permalan/signing-key` y no se lo pases a nadie.
- Si pierdes ese archivo pero sigues en el PC donde creaste el mundo, usa `/permalan perms claim`; después cada amigo escribe `/permalan perms retrust` una vez.
- Los permisos ordenan la partida entre amigos, no son una caja fuerte: quien tiene la invitación puede llegar a los archivos del mundo en la nube. No la publiques.

## 9. El indicador de guardado

Mientras juegas, arriba a la derecha aparece una pequeña nube, sin texto:

- **Se va llenando de verde**: el mundo se está subiendo a la nube; cuando está entera verde, se ha guardado.
- **Se pone roja**: no se ha podido guardar la copia. Encima del inventario aparece el aviso «No se ha podido guardar la copia en la nube» y los detalles están en el panel **PermaLAN** (Esc → PermaLAN). Se volverá a intentar en la siguiente copia.

Al salir del mundo (**Guardar y salir**) o cerrar el juego, aparece la pantalla **«Guardando mundo en la nube…»** con una barra de progreso. Espera a que termine: el mod cierra el juego cuando el guardado acaba. Si la nube no responde, a los 3 minutos se cerrará igualmente y lo que falte se subirá la próxima vez que alguien aloje el mundo.

## 10. Problemas frecuentes

**No conecta.**
- Comprueba que la invitación está pegada entera y sin espacios raros (empieza por `permalan1:`).
- Si dice que el anfitrión está alojando pero no se puede llegar, suele ser la red: intentad que el anfitrión active UPnP en el router. La conexión directa suele funcionar; si no, se prueban las demás.
- Si dice que el mundo no tiene ninguna copia en la nube, el anfitrión todavía no ha terminado la primera subida.

**No me sale «Abrir Apps Script» ni «Copiar script».**
- Es normal: ya no hacen falta. Elige **Google Drive → Un clic (recomendada)** e inicia sesión. Si prefieres el script, elige **Apps Script (avanzada)**.

**Google Drive con Apps Script: «Drive API has not been used in project…» (error 403).**
- El proyecto de Apps Script del puente no tiene activada la API de Drive. En el editor de Apps Script: **Servicios** (el + de la izquierda) → **Drive API** → **Añadir**. Guarda, ejecuta `autorizar` otra vez y crea una versión nueva de la implementación (Implementar → Gestionar implementaciones → editar → Versión nueva).

**Mods distintos.**
- Todos los jugadores deben tener los mismos mods y versiones. PermaLAN lo comprueba antes de conectar o de abrir el mundo:
  - **Te falta un mod del mundo:** no te deja entrar ni abrirlo (abrirlo sin él borraría sus bloques). Instala el mod con la versión que indica.
  - **Tienes otra versión:** avisa y puedes continuar igualmente, aunque algo podría fallar.
  - **Vas a abrir el mundo con mods nuevos:** avisa de que a partir de entonces todos los necesitarán. Si cancelas, no cambia nada.
- Los mods solo visuales u opcionales (Sodium, Iris, Mod Menu…) y las librerías no cuentan. Si aun así sale un aviso por un mod que no importa, el anfitrión puede añadirlo en **Ajustes del mundo → Mods ignorados**.

**Otro jugador es maestro.**
- Es lo normal: solo puede alojar uno a la vez. Si ya hay un maestro, te conectas a su partida automáticamente. Si quieres alojarlo tú, espera a que el maestro actual salga (o pídele que salga) y entra de nuevo.

**El mundo de la nube es más nuevo.**
- Si tu copia local es más antigua que la de la nube, el mod no deja que la subas encima: primero descarga la versión nueva de la nube y luego abres el mundo. Así nadie pisa los cambios de los demás.
- Si el maestro pierde la conexión y otro jugador toma el control, el antiguo maestro verá el aviso «Ya no eres el maestro de este mundo». Pulsa **Volver al menú** y entra otra vez en el mundo para jugar con la versión buena.

**Más ayuda.**
- **PermaLAN → Depuración: Sí** muestra en pantalla y en el chat información detallada de cada subida y conexión, útil si pides ayuda.
