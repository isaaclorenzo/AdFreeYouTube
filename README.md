# Anti-Ads YouTube (AdFreeYouTube)

App Android en **Kotlin nativo** (minSdk 26 = Android 8.0+) que bloquea los anuncios de YouTube y de otras apps usando una **VPN local con filtro DNS**: todas las consultas DNS del teléfono pasan por la app, que responde NXDOMAIN a los dominios de publicidad y reenvía el resto a 8.8.8.8.

## Cómo funciona

1. Al abrir la app comprueba con `PackageManager` que YouTube está instalada (`com.google.android.youtube`). Si no lo está, lo dice en pantalla.
2. El botón grande "ACTIVAR ANTI-ADS" lanza `AdBlockVpnService` (servicio VPN en primer plano). Android pide permiso de VPN la primera vez.
3. El servicio levanta una interfaz VPN con DNS propio (`10.211.0.2`, la única dirección que se enruta por la VPN) y un hilo que:
   - Parsea cada consulta DNS (`DnsParser.questionName`).
   - Si el dominio coincide (por sufijo) con la lista de `assets/ad_domains.txt`, responde **NXDOMAIN** → el anuncio no carga.
   - Si no, reenvía la consulta a **8.8.8.8** y devuelve la respuesta real.
4. La notificación persistente muestra el estado y trae una acción para parar.

## Estructura

```
AdFreeYouTube/
├── settings.gradle.kts, build.gradle.kts, gradle.properties
└── app/
    ├── build.gradle.kts          (AGP 8.5.2, Kotlin 2.0.0, compileSdk 34)
    └── src/main/
        ├── AndroidManifest.xml
        ├── java/com/adfreeyoutube/
        │   ├── MainActivity.kt       (UI: botón grande + detección de YouTube)
        │   ├── AdBlockVpnService.kt  (VpnService + bucle DNS)
        │   ├── DnsParser.kt          (parseo DNS y respuesta NXDOMAIN)
        │   ├── IpUdpPacket.kt        (cabeceras IPv4/UDP de los paquetes del TUN)
        │   └── AdDomainFilter.kt     (carga y coincidencia de dominios)
        ├── assets/ad_domains.txt     (lista editable de dominios de ads)
        └── res/ (layout, drawable, strings, themes)
```

## Compilar (en cualquier PC con Android Studio)

1. Abre la carpeta `AdFreeYouTube` en Android Studio (Hedgehog o superior).
2. Deja que sincronice Gradle (descargará AGP/Kotlin automáticamente).
3. `Run ▶` en tu teléfono, o `Build → Build Bundle(s)/APK(s) → Build APK(s)` para generar el APK en `app/build/outputs/apk/`.

Alternativa sin IDE: con JDK 17 y Gradle 8.x instalados, `gradle :app:assembleDebug` genera el APK. (No se incluye el wrapper de Gradle; Android Studio lo genera al abrir.)

## Personalizar la lista de bloqueo

Edita `app/src/main/assets/ad_domains.txt`: una línea por dominio, `#` para comentarios. La coincidencia es por sufijo, así que `doubleclick.net` bloquea también `ads.doubleclick.net`, etc. Puedes mergear listas públicas (Hagezi, StevenBlack) convirtiendo cada dominio a una línea.

## Por qué YouTube no detecta este bloqueo (ni te bloquea la cuenta)

El filtrado es **pasivo a nivel de red**: la app no modifica YouTube, no inyecta código ni cambia la UI. YouTube solo ve respuestas DNS, y un NXDOMAIN es indistinguible de un dominio que simplemente no existe. Medidas concretas ya integradas:

- **Lista conservadora**: solo dominios exclusivamente publicitarios. Nunca se bloquean dominios de contenido/UI de YouTube (`youtube.com`, `googlevideo.com`, `ytimg.com`), así la app se comporta "normal" para Google.
- **Resolver upstream = 8.8.8.8** (el propio Google): las consultas se reenvían sin modificar, por lo que Google ve exactamente las mismas queries que sin la app.
- **Sin huella en la app**: no hay extensiones ni APK modificadas (las causas reales de baneo en YouTube son las APK mod tipo ReVanced y las extensiones con fingerprint en el DOM).

Regla para ampliar la lista sin riesgos: añade solo dominios que sean **exclusivamente de publicidad**; si dudas, comprueba en una sesión de YouTube normal a qué dominio resuelve antes de bloquearlo.

## Limitaciones honestas

- YouTube sirve algunos anuncios **desde los mismos dominios que el contenido** (`youtube.com`, `googlevideo.com`). Esos no se pueden bloquear por DNS sin romper el vídeo; la lista cubre los dominios de ads de terceros (pre-roll de otras marcas, banners, anuncios en inicio).
- Solo se filtra DNS sobre **UDP** (lo que usa Android por defecto). Consultas DNS por TCP (raro en móvil) se reenvían sin filtrar.
- La VPN está restringida a la app de YouTube (`addAllowedApplication`), así que el filtro DNS actúa específicamente sobre el tráfico de YouTube; el resto del teléfono no se ve afectado.
- Para bloquear el 100% de los anuncios de YouTube haría falta modificar la app (ReVanced), que es otro camino.