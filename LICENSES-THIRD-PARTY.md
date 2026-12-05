# Third-Party Licenses & Notices — KeyNexo+ v1.0.0

> **Scope:** Original KeyNexo+ source code and branding are **Copyright (c) 2026 Fredy Soto — Savage Studio. All rights reserved** (see [`LICENSE`](LICENSE)).  
> The third-party components listed below remain governed exclusively by their own respective licenses; KeyNexo+'s proprietary copyright notice does not apply to or restrict rights granted under these third-party licenses.

| Component | Copyright Holder / Project | Version | License | Attribution / Notice | Redistribution & Coexistence Notes |
| --- | --- | --- | --- | --- | --- |
| **AndroidX** (`core-ktx`, `lifecycle-runtime-ktx`, `lifecycle-viewmodel-compose`, `activity-compose`) & **Jetpack Compose** (`compose-bom`, `ui`, `material3`) | Google / Android Open Source Project | BOM `2024.06.00`, Core `1.13.1`, Lifecycle `2.8.4`, Activity `1.9.1` | **Apache License 2.0** | Preserve copyright & Apache 2.0 notice | Permissive; compatible with All Rights Reserved app source & APK redistribution. |
| **Kotlin Standard Library & Kotlinx Coroutines** | JetBrains s.r.o. | Kotlin `1.9.24`, Coroutines `1.8.1` | **Apache License 2.0** | Preserve copyright & Apache 2.0 notice | Permissive; compatible with All Rights Reserved app source & APK redistribution. |
| **Bouncy Castle (`bcprov-jdk18on` / `BouncyCastle.Cryptography`)** | Legion of the Bouncy Castle Inc. | Android `1.87` / .NET `2.7.0` | **Bouncy Castle License (MIT-style)** | Preserve copyright & permission notice | Permissive; compatible with APK, Windows installer, and All Rights Reserved source. |
| **.NET 10 Runtime & Windows Forms** | Microsoft Corporation | `.NET 10` (`net10.0-windows`, SDK `10.0.404`) | **MIT License** | Preserve copyright & MIT notice | Permissive; self-contained Windows installer redistribution allowed. |
| **ESP-IDF & TinyUSB (`esp_tinyusb`)** *(reference firmware)* | Espressif Systems / Ha Thach (TinyUSB) | ESP-IDF `v5.4.4` | **Apache License 2.0 / MIT License** | Preserve upstream notices | Permissive; compatible with separate source-available application code. |
| **JUnit 4** *(unit tests only — not shipped in APK)* | JUnit Team | `4.13.2` | **Eclipse Public License 1.0** | Test dependency only | Not redistributed in release APK or Windows installer. |
| **FrequencyWords Base Lexicons** (`es_words.tsv`, `en_words.tsv`) | Hermit Dave (2016), derived from OpenSubtitles | 2016 base + KeyNexo+ curated supplements | **Upstream scripts: MIT License; Upstream word-list data: CC BY-SA 4.0 (ShareAlike)** *(see audit note below)* | Attribution to Hermit Dave (`LICENSE-FrequencyWords.txt`, `NOTICE-UnifiedVocabulary.txt`) | **IMPORTANT SHAREALIKE NOTE:** See Section 2 below regarding `CC BY-SA 4.0` applicability to adapted word-list datasets vs. separate application source code. |

---

## Important Audit Note on Offline Dictionary Datasets (`es_words.tsv`, `en_words.tsv`)

1. The base frequency lists (`es_words.tsv`, `en_words.tsv`) originate from **Hermit Dave's FrequencyWords (2016)**. While the FrequencyWords repository *code/scripts* are licensed under **MIT** (copied in `app/src/main/assets/dict/LICENSE-FrequencyWords.txt`), the upstream FrequencyWords *word-list data* derived from OpenSubtitles is documented upstream under **Creative Commons Attribution-ShareAlike 4.0 International (`CC BY-SA 4.0`)**.
2. Under `CC BY-SA 4.0`:
   - Attribution to the upstream creator and indication of modifications are required.
   - Any adapted word-list dataset derived from a `CC BY-SA 4.0` list (including `es_words.tsv` with merged KeyNexo+ supplements) must itself be shared under `CC BY-SA 4.0` without applying proprietary restrictions to that dataset.
   - The ShareAlike condition applies to the **adapted dictionary dataset files**, not to the independent KeyNexo+ application source code (Kotlin / C# / C), which remains **All Rights Reserved**.
3. No proprietary third-party dictionary content, fonts, or unapproved artwork are bundled. All KeyNexo+ logos, icons, and Savage Studio institutional artwork are original assets owned by Fredy Soto — Savage Studio.
