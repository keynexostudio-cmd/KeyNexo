# KeyNexo+ — Recursos preparados para futuro instalador de Windows (Fase D.5.3.7)

Actualmente el repositorio **no incluye un proyecto de instalador de Windows** (Inno Setup, WiX, NSIS o MSIX).
Conforme a la fase D.5.3.7, no se ha creado ningún sistema de instalador sin aprobación explícita del usuario; estos recursos quedan listos y organizados para una integración futura:

| Archivo | Origen aprobado | Uso previsto en el instalador |
| --- | --- | --- |
| `keynexo_installer_icon.ico` | Imagen 1 — Propuesta Visual 2 (K/N +) | Icono del ejecutable del instalador (`SetupIconFile`) y accesos directos (16, 24, 32, 48, 64, 128, 256 px) |
| `savage_studio_welcome_1024x1024.png` | Imagen 2 — Arte institucional Savage Studio | Imagen principal de bienvenida / presentación en alta resolución (1024×1024, relación 1:1) |
| `savage_studio_wizard_164x314.bmp` | Imagen 2 — Arte institucional Savage Studio | Panel lateral estándar de asistentes tipo Inno Setup / NSIS (`WizardImageFile`, 164×314 px sin distorsión) |

Los archivos originales aprobados por el usuario se conservan sin modificar en `docs/branding/originals/`.
