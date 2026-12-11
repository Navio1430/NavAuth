
## NavAuth is available in alpha version ❗
As of now, only an alpha version is available.
We are working on additional configuration options and other improvements to prepare for the release of NavAuth 1.0.

<div align="center">

  <h1>NavAuth 🔐 - autologin plugin</h1>
  <p><b>NavAuth</b> is a next-generation Minecraft login plugin built for <b>speed</b>, <b>security</b>, and seamless player authentication. Designed with modern servers in mind, it combines <b>performance</b>, <b>reliability</b>, and <b>integration flexibility</b>.</p>

  [![Velocity](https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/cozy/supported/velocity_vector.svg)](https://modrinth.com/plugin/navauth)
  [![Github](https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/cozy/available/github_vector.svg)](https://github.com/Navio1430/NavAuth)

[//]: # (  [![Modrinth]&#40;https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/cozy/available/modrinth_vector.svg&#41;]&#40;https://modrinth.com/plugin/navauth&#41;)

  [![Gradle](https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/cozy/built-with/gradle_vector.svg)](https://gradle.org/)
  [![Kotlin](assets/built_with_kotlin.svg)](https://kotlinlang.org/docs/home.html)

  [![Documentation](https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/cozy/documentation/generic_vector.svg)](https://navio1430.github.io/NavAuth/docs)
  [![Kotlin](assets/read_javadoc.svg)](https://navio1430.github.io/NavAuth/javadoc)

</div>
<br>

> [!IMPORTANT]
> How is AI used in this repo? AI agents with Sapphire's advanced proprietary tools run and test NavAuth on real servers,
and AI helps us with security research. Our tools let us cover stress tests,
authentication for hundreds of premium accounts, and other key scenarios. Before we commit or merge anything,
we review the code ourselves.

## Join our Discord server
[![discord](https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/compact/social/discord-plural_vector.svg)](https://discord.gg/eSTjEgtXBy)

## 🧱 Main principles
- be an auth/login plugin not an anti-vpn plugin
- simple, fast & secure

## 📊 Features

### 🚀 Some of the NavAuth features
- **Premium Auto-Login**
- **[2FA](https://navio1430.github.io/NavAuth/docs/general/2fa.html)**
- [Offline encryption](https://navio1430.github.io/NavAuth/docs/general/offline-encryption.html): encrypted connections for cracked players (1.20.5+)
- **[Multification](https://navio1430.github.io/NavAuth/docs/configuration/multification.html)**
- [Migration from other plugins](https://navio1430.github.io/NavAuth/docs/migration/migration.html)
- [Database type migrations](https://navio1430.github.io/NavAuth/docs/migration/database-type-migration.html)
- Configurable encryption queue
- [Passwords moved to the configured hashing algorithm on login](https://navio1430.github.io/NavAuth/docs/configuration/passwords.html)
- Configurable external Mojang profile API usage

### 🧩 Integrations
- AjQueue integration 

### 🔒 In NavAuth password cracking takes more than TWELVE TRILLION (1.2 × 10^13) times longer than in the worst login plugins.
Cracking the whole database of a bad plugin takes less than a **FEW MINUTES**.

### ❗**NOT** included

- **Anti-Bot** - use [Sonar](https://github.com/jonesdevelopment/sonar/) for that
- **Anti-VPN**
- block multiple accounts per IP - not supported. NavAuth stores no IP addresses; use other plugins
  (like Anti-VPN's) for that.

## 👥 Contributors

Thanks to **NavAuth contributors**:
- urhatedjack - logo design  
- [KotreQ](https://github.com/KotreQ) - help with the QR code generation
- [WejsoneKK](https://github.com/WejsoneKK) - commands configuration feature
- [ThomasWega](https://github.com/ThomasWega) - bug hunting
- [Pawelusze](https://github.com/Pawelusze) - security scans

Thanks to **Discord support team**:
- [Blavez](https://github.com/Blavezz)
- [Jakub](https://github.com/jakmar06)
- 403

Thanks to people responsible for **QA**:
- [Jakub6666](https://github.com/jakmar06)
- [Helios](https://github.com/Helios3991)

Thanks to people that kept **LibreLoginProd alive** until NavAuth release and keep **Sapphire Hub alive**:
- [vuxeim](https://github.com/vuxeim) - newest versions supporter
- [Helios](https://github.com/Helios3991) - support on Discord
- [Jakub](https://github.com/jakmar06) - support on Discord

## 📘 Basic info

### 🧩 Requirements

* Java 25
* Velocity 4.1.2+
* Limbo server e.g., NanoLimbo, PicoLimbo
* Velocity forwarding set to MODERN
* All backend servers must be 1.13+ (because of modern forward)

### FAQ
Q: Why have I switched from maintaining LibreLoginProd?  
A: Please check [offer page](https://navio1430.github.io/NavAuth/docs/offer.html) for more info.

Q: Why is NavAuth almost 40MB in size?  
A: We bundle all the dependencies into one file.
> Downloading dependencies at runtime - where an application fetches required libraries upon startup or during execution rather than bundling them beforehand is generally considered bad practice in production environments due to reliability risks, performance overhead, and security concerns

If size matters more to you (e.g. an upload limit), each release also has a ~2 MB lite jar. It downloads the libraries once and uses only files whose SHA-256 matches the one built into the jar: see [Full and lite jar](https://navio1430.github.io/NavAuth/docs/general/full-and-lite-jar.html).

### 📜 License

NavAuth is licensed under the GNU AGPL v3. See the license file for more information.

[![GNU AGPL Logo](https://www.gnu.org/graphics/agplv3-155x51.png)](https://www.gnu.org/licenses/agpl-3.0.en.html)

## 💡 TODO List
Planned features are described in [Documentation](https://navio1430.github.io/NavAuth/docs/offer.html#%F0%9F%9A%80-planned-features)
