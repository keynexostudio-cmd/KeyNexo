# AndroidRemote — Fase D.5.2.1: Firmware Inicial ESP32-S3 USB HID (Teclado + Ratón)

## 1. Requisitos previos (ESP-IDF en Windows 11)

En la auditoría del equipo se confirmó que el adaptador **CH343** está operativo en **`COM5`** (`USB\VID_1A86&PID_55D3\5A4E120972`), pero **ESP-IDF todavía no está instalado** en este PC.

1. Descarga e instala **ESP-IDF v5.3.2** (o **v5.4 estable**) mediante el instalador oficial de Espressif para Windows (`dl.espressif.com/dl/esp-idf/`).
2. Abre el acceso directo **«ESP-IDF 5.x PowerShell»** (o **«ESP-IDF 5.x CMD»**).

## 2. Verificación previa del hardware (sin flashear todavía)

Conecta **SOLO** el puerto USB-C derecho (CH343 / UART) al PC Windows 11 y ejecuta:

    esptool.py --port COM5 flash_id

Comprueba el tamaño real de Flash (esperado `16MB` para N16) y la revisión del chip ESP32-S3. Si tu placa reporta 8 MB o 4 MB en lugar de 16 MB, ajusta `sdkconfig.defaults` antes de compilar.

## 3. Compilación y flasheo manual

Dentro de **ESP-IDF PowerShell**:

    cd D:\Downloads\AndroidRemote\Experimental\ESP32-S3\AndroidRemote-D5.2.1-HID
    idf.py set-target esp32s3
    idf.py build

Artefactos generados tras `idf.py build`:
- `build\bootloader\bootloader.bin`
- `build\partition_table\partition-table.bin`
- `build\androidremote_esp32s3_hid.bin`

Para flashear explícitamente en `COM5`:

    idf.py -p COM5 flash

## 4. Recuperación con botones BOOT y RESET (si el flasheo falla)

1. Mantén pulsado el botón **BOOT**.
2. Pulsa y suelta brevemente el botón **RESET** (mientras sigues sujetando **BOOT**).
3. Suelta el botón **BOOT** (el ESP32-S3 queda en modo descarga ROM).
4. Ejecuta de nuevo `idf.py -p COM5 flash`.
5. Al terminar, pulsa **RESET** una vez.

## 5. Pruebas físicas obligatorias (en orden estricto)

### Prueba 1 — Programación (1 solo cable en puerto derecho CH343)
- Verifica `COM5`, compila y flashea. Confirma que no aparecen errores de PSRAM/Flash en `idf.py -p COM5 monitor`.

### Prueba 2 — Enumeración USB HID nativa (1 solo cable en puerto izquierdo OTG)
1. **Desconecta primero el cable del puerto derecho (CH343).**
2. Conecta **únicamente** el puerto USB-C izquierdo (USB nativo ESP32-S3) a Windows 11.
3. Abre **Administrador de dispositivos** en Windows 11.
4. Verifica que aparecen los dispositivos HID estándar (`Teclados → Dispositivo de teclado HID`, `Mouse y otros dispositivos señaladores → Mouse compatible con HID`, `Dispositivos de interfaz de usuario → AndroidRemote USB HID Bridge D5.2.1`).
5. **Confirmación de seguridad:** verifica durante 30 segundos que no se mueve el cursor ni se escribe ningún carácter ni se pulsa ningún botón automáticamente.

### Prueba 3 — Seguridad eléctrica antes de usar dos cables simultáneamente
- **NO** sueldes ni puentees los pads `USB-OTG` ni `IN-OUT` de la parte trasera de la placa.
- **NO** conectes simultáneamente el Xiaomi Poco F5 (puerto CH343) y Windows 11 (puerto USB nativo) hasta verificar con el esquemático exacto o con multímetro que existe diodo Schottky de aislamiento entre los rieles VBUS de ambos conectores USB-C (riesgo de retroalimentación VBUS entre dos hosts USB).
