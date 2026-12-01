idf_component_register(
    SRCS
        "main.c"
        "uart_protocol.c"
    INCLUDE_DIRS "."
    REQUIRES
        driver
        esp_timer
        espressif__esp_tinyusb
)
