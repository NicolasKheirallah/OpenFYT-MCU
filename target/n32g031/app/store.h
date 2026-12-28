#ifndef OPENFYT_STORE_H
#define OPENFYT_STORE_H
#include "core.h"

/* Settings log in flash pages the original firmware does not use. Each save goes to the
 * page holding the oldest record. Its first word is written last, so an interrupted save
 * leaves the previous record in force. */
enum { STORE_PAGES=4, STORE_PAGE=512, STORE_VERSION=1 };
#ifndef STORE_BASE
#define STORE_BASE 0x0800E000u
#endif
/* Only reported: this start converted the original firmware's settings, or applied those built into the image. */
typedef enum { STORE_EMPTY, STORE_OK, STORE_FAILED, STORE_FOREIGN, STORE_IMPORTED, STORE_PRESET } StoreStatus;
StoreStatus store_load(Settings *settings);
/* No complete record of any version. EMPTY alone only means none that this one can read. */
bool store_blank(void);
/* Never erases a complete record of another version. FOREIGN: no other page is left. */
StoreStatus store_save(const Settings *settings);
/* For test harnesses that overwrite the settings flash directly, bypassing this module. */
void store_invalidate(void);

bool flash_erase(uint32_t address);
bool flash_program(uint32_t address, uint32_t value);
uint32_t flash_read(uint32_t address);
#endif
