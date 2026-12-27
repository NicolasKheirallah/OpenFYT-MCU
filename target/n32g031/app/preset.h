#ifndef OPENFYT_PRESET_H
#define OPENFYT_PRESET_H
#include "core.h"

/* Settings that build.py --settings put into the image. They replace the stored ones once: the
 * settings remember the last set applied, so what is changed later stays until an image with
 * other settings comes. REFUSED: they do not fit the rest, so load the settings again. */
typedef enum { PRESET_NONE, PRESET_APPLIED, PRESET_REFUSED } PresetResult;
PresetResult preset_apply(Settings *settings);
#endif
