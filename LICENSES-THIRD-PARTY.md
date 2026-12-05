# Third-Party Licenses & Notices — KeyNexo+ v1.0.0

> **Scope:** Original KeyNexo+ source code, original educational/context dictionary entries (`educational_*.tsv`, `context_*.tsv`), original onomastic compilation (`names_latam_us.tsv`), and official branding are **Copyright (c) 2026 Fredy Soto — Savage Studio. All rights reserved** (see [`LICENSE`](LICENSE)).  
> The third-party components and CC BY-SA 4.0 datasets listed below remain governed exclusively by their own respective licenses; KeyNexo+'s proprietary copyright notice does **not** apply to or restrict rights granted under these third-party licenses.

| Component | Copyright Holder / Project | Version | License | Attribution / Notice | Redistribution & Coexistence Notes |
| --- | --- | --- | --- | --- | --- |
| **AndroidX** (`core-ktx`, `lifecycle-runtime-ktx`, `lifecycle-viewmodel-compose`, `activity-compose`) & **Jetpack Compose** (`compose-bom`, `ui`, `material3`) | Google / Android Open Source Project | BOM `2024.06.00`, Core `1.13.1`, Lifecycle `2.8.4`, Activity `1.9.1` | **Apache License 2.0** | Preserve copyright & Apache 2.0 notice | Permissive; compatible with All Rights Reserved app source & APK redistribution. |
| **Kotlin Standard Library & Kotlinx Coroutines** | JetBrains s.r.o. | Kotlin `1.9.24`, Coroutines `1.8.1` | **Apache License 2.0** | Preserve copyright & Apache 2.0 notice | Permissive; compatible with All Rights Reserved app source & APK redistribution. |
| **Bouncy Castle (`bcprov-jdk18on` / `BouncyCastle.Cryptography`)** | Legion of the Bouncy Castle Inc. | Android `1.87` / .NET `2.7.0` | **Bouncy Castle License (MIT-style)** | Preserve copyright & permission notice | Permissive; compatible with APK, Windows installer, and All Rights Reserved source. |
| **.NET 10 Runtime & Windows Forms** | Microsoft Corporation | `.NET 10` (`net10.0-windows`, SDK `10.0.404`) | **MIT License** | Preserve copyright & MIT notice | Permissive; self-contained Windows installer redistribution allowed. |
| **ESP-IDF & TinyUSB (`esp_tinyusb`)** *(reference firmware)* | Espressif Systems / Ha Thach (TinyUSB) | ESP-IDF `v5.4.4` | **Apache License 2.0 / MIT License** | Preserve upstream notices | Permissive; compatible with separate source-available application code. |
| **JUnit 4** *(unit tests only — not shipped in APK)* | JUnit Team | `4.13.2` | **Eclipse Public License 1.0** | Test dependency only | Not redistributed in release APK or Windows installer. |
| **Adapted FrequencyWords Word Lists** (`app/src/main/assets/dict/es_words.tsv`, `en_words.tsv`) | Hermit Dave (2016), derived from OpenSubtitles; adapted by KeyNexo+ / Savage Studio | 2016 base + D.5.3.8/D.5.3.9 additions | **CC BY-SA 4.0** (word-list data) / **MIT** (upstream scripts) | `app/src/main/assets/dict/LICENSE-FrequencyWords.txt`, `NOTICE-UnifiedVocabulary.txt`, `NOTICE-SpanishSupplement.txt` | **ShareAlike applies strictly to these adapted word-list files (`es_words.tsv`, `en_words.tsv`), which are distributed under CC BY-SA 4.0 (`https://creativecommons.org/licenses/by-sa/4.0/`).** Independent KeyNexo+ application source code remains All Rights Reserved. |

---

## Dataset Provenance Summary

1. **FrequencyWords-Derived Datasets (CC BY-SA 4.0):**
   - `app/src/main/assets/dict/es_words.tsv` (34,696 entries: Hermit Dave 2016 Spanish base + KeyNexo+ accented/regional/technical additions)
   - `app/src/main/assets/dict/en_words.tsv` (18,053 entries: Hermit Dave 2016 English base + KeyNexo+ curated additions)
   - Upstream reference: `https://github.com/hermitdave/FrequencyWords` · License: `https://creativecommons.org/licenses/by-sa/4.0/`
2. **Independently Authored Project Assets (All Rights Reserved — Fredy Soto / Savage Studio):**
   - `app/src/main/assets/dict/educational_es.tsv`, `educational_en.tsv`, `context_es.tsv`, `context_en.tsv` (original educational/context entries; see `LICENSE-EducationalDictionary.txt`).
   - `app/src/main/assets/dict/names_latam_us.tsv` (independently compiled public onomastic list; zero private customer records).
   - Official KeyNexo+ icons, Savage Studio artwork, and all original Kotlin, C#, C, and Inno Setup source code.
