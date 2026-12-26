#ifndef OPENFYT_SCENARIO_H
#define OPENFYT_SCENARIO_H
#include <stdbool.h>

/* Runs a scenario against the controller logic. Format in scenarios/README.md.
 * print receives one line at a time. Returns true when every expectation held. */
typedef void (*ScenarioPrint)(void *context, const char *line);
bool scenario_run(const char *text, ScenarioPrint print, void *context);
#endif
