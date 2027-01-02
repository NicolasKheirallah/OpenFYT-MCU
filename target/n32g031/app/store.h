#ifndef OPENFYT_STORE_H
#define OPENFYT_STORE_H
#include "core.h"

/* Settings log in flash pages the original firmware does not use. A save never touches
 * the page most recently loaded; its first word is written last, so a cut leaves the
 * previous record in force. */
enum { STORE_PAGES=2, STORE_PAGE=512, STORE_VERSION=1 };
#ifndef STORE_BASE
#define STORE_BASE 0x0800E800u
#endif
/* Last page of the shipped mcu-v0.6.x 4-page log (0x0800E000-E7FF). An update to this
 * layout erases/overwrites pages 0-2 and leaves page 3 intact. */
#define STORE_LEGACY_LAST 0x0800E600u
/* Only reported: this start converted the original firmware's settings, or applied those built into the image. */
typedef enum { STORE_EMPTY, STORE_OK, STORE_FAILED, STORE_FOREIGN, STORE_IMPORTED, STORE_PRESET } StoreStatus;
StoreStatus store_load(Settings *settings);
/* Fallback for a CRC-valid record from another version when no current record is usable. */
StoreStatus store_load_foreign(Settings *settings);
/* One-page fallback for upgrading from mcu-v0.6.x. FAILED means a complete legacy record
 * was present but could not be made valid; EMPTY means no complete record was present. */
StoreStatus store_load_legacy(Settings *settings);
/* No complete CRC-valid record of any version in the current log. */
bool store_blank(void);
/* Never erases a complete record of another version or the loaded page.
 * FOREIGN is a no-write condition: no other page is left. */
StoreStatus store_save(const Settings *settings);
/* For test harnesses that overwrite the settings flash directly, bypassing this module. */
void store_invalidate(void);

bool flash_erase(uint32_t address);
bool flash_program(uint32_t address, uint32_t value);
#if defined(__ARM_ARCH_6M__)
/* Flash is word-addressable on the MCU. Keep volatile reads at the call site. */
static inline uint32_t flash_read(uint32_t address) { return *(volatile const uint32_t *)address; }
#else
uint32_t flash_read(uint32_t address);
#endif
/* The image holds these once, in board.c. The host tests link the modules one by one. */
#if !defined(__ARM_ARCH_6M__)
#define FLASH_SHARED static inline
#endif
#ifdef FLASH_SHARED
/* True if nothing is written from this address to the end of its page. */
FLASH_SHARED bool flash_blank(uint32_t at) {
    do { if(flash_read(at)!=0xFFFFFFFFu) return false; at+=4; } while(at&(STORE_PAGE-1));
    return true;
}
/* Erases only what is not blank. False if that failed. */
FLASH_SHARED bool flash_clean(uint32_t page) { return flash_blank(page) || flash_erase(page); }
#else
bool flash_blank(uint32_t at);
bool flash_clean(uint32_t page);
#endif
#endif
