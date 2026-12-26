#include "model.h"
#include <inttypes.h>
#include <stdio.h>
#include <string.h>

static bool number(const char *p, uint64_t *value)
{
    if (!*p) return false;
    uint64_t n = 0;
    for (; *p; ++p) {
        if (*p < '0' || *p > '9') return false;
        unsigned d = (unsigned)(*p - '0');
        if (n > (UINT64_MAX - d) / 10U) return false;
        n = n * 10U + d;
    }
    *value = n;
    return true;
}

static bool execute(Model *s, const char *line)
{
    uint64_t ms;
    if (!strcmp(line, "on")) return model_apply(s, IGNITION_ON, 0);
    if (!strcmp(line, "off")) return model_apply(s, IGNITION_OFF, 0);
    return !strncmp(line, "wait ", 5) && number(line+5, &ms) &&
           model_apply(s, ADVANCE, ms);
}

int main(int argc, char **argv)
{
    uint64_t grace = 1000, sleep = 5000;
    if (argc != 1 && (argc != 3 || !number(argv[1], &grace) || !number(argv[2], &sleep))) {
        fputs("usage: openfyt-sim [grace_ms sleep_ms]\n", stderr);
        return 2;
    }
    Model s = model_new(grace, sleep);
    char line[80];
    unsigned long index = 0;
    for (;;) {
        size_t used = 0;
        int ch;
        ++index;
        while ((ch = getchar()) != EOF && ch != '\n') {
            if (ch == 0 || used >= sizeof line - 1) goto invalid;
            line[used++] = (char)ch;
        }
        if (ch == EOF && !used) break;
        if (used && line[used - 1] == '\r') --used;
        line[used] = 0;
        if (!execute(&s, line)) goto invalid;
        printf("{\"ms\":%" PRIu64 ",\"phase\":\"%s\",\"remaining_ms\":%" PRIu64
               ",\"starts\":%" PRIu64 ",\"wakes\":%" PRIu64 "}\n",
               s.now_ms, phase_name(s.phase), s.remaining_ms, s.starts, s.wakes);
        if (fflush(stdout) != 0) return 1;
    }
    return ferror(stdin) ? 1 : 0;
invalid:
    fprintf(stderr, "invalid input or overflow on line %lu\n", index);
    return 2;
}
