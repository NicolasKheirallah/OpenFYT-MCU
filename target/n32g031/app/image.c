/* Fields that the resident bootloader checks, at the offsets where it expects them. */
#include <stdint.h>
#ifndef IMAGE_FAMILY
#define IMAGE_FAMILY "N32G031.Page0_5K.Flash64K.FYT.*.*"
#endif
#ifndef VERSION_TEXT
#define VERSION_TEXT "OpenFYT 0.1 NOR_53_L7870_N32"
#endif
__attribute__((used,section(".info"))) const char image_family[64]=IMAGE_FAMILY;
__attribute__((used,section(".info"))) const char image_product[64]="FYT-3000";
__attribute__((used,section(".info"))) const char image_version[128]=VERSION_TEXT;
__attribute__((used,section(".info"))) const unsigned char image_mark[4]={0xF1,0xF2,0xF3,0xF4};
/* The bootloader ignores what follows its mark. See integrity.c; build.py fills this in. */
__attribute__((used,section(".info"))) const volatile uint32_t image_check[3]={0};
