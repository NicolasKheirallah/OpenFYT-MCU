#ifndef OPENFYT_IMPORT_H
#define OPENFYT_IMPORT_H
#include "core.h"

/* One-time, read-only conversion of the original firmware's saved settings.
 *
 * The layout was derived from the original firmware, so this is reference-side work.
 * Eight 512-byte pages from 0x0800F000. Word 0 of a page is 0x0000EEEE once it has been
 * claimed. Word 1 stays erased while the page is being filled and is 0 once it is the
 * page in force. Words 2 to 127 are appended records, key<<16 | value, and the last
 * record of a key counts. On L7870 the 124 values form a 248-byte table, high byte first. Value 122
 * marks the table as intact: 0x5656, or 0xA956 once an update has been requested.
 * L6315 uses 112 values with marker bytes at 221 and 222, spanning two records. */
#ifndef STOCK_BASE
#define STOCK_BASE 0x0800F000u
#endif
enum { STOCK_PAGES=8, STOCK_PAGE=512 };
/* Always fills settings: defaults, then each stored value whose form is unambiguous.
 * False, with defaults only, if there is no intact original data. */
bool import_stock(Settings *settings);
#endif
