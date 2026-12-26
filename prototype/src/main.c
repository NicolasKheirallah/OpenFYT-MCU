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

/* Returns null on success, otherwise the reason. */
static const char *execute(Model *s, const char *line, Changes *edges)
{
    uint64_t ms = 0;
    Event event;
    if (!strcmp(line, "on")) event = IGNITION_ON;
    else if (!strcmp(line, "off")) event = IGNITION_OFF;
    else if (!strncmp(line, "wait ", 5) && line[5] && line[5+strspn(line+5, "0123456789")] == 0) {
        if (!number(line+5, &ms)) return "number out of range";
        event = ADVANCE;
    } else return "syntax";
    ModelResult result = model_try(s, event, ms, edges);
    return result == MODEL_OK ? NULL : model_error(result);
}

int main(int argc, char **argv)
{
    uint64_t grace = 1000, sleep = 5000;
    bool trace = argc > 1 && !strcmp(argv[1], "--trace");
    if (trace) { --argc; ++argv; }
    if (argc != 1 && (argc != 3 || !number(argv[1], &grace) || !number(argv[2], &sleep))) {
        fputs("usage: openfyt-sim [--trace] [grace_ms sleep_ms]\n", stderr);
        return 2;
    }
    Model s = model_new(grace, sleep);
    Changes edges;
    if (trace) {
        printf("{\"schema\":\"openfyt.trace/1\",\"source\":\"synthetic\",\"grace_ms\":\"%" PRIu64
               "\",\"sleep_ms\":\"%" PRIu64 "\"}\n", grace, sleep);
        if (fflush(stdout) != 0) return 1;
    }
    char line[81];
    unsigned long index = 0;
    const char *reason;
    for (;;) {
        size_t used = 0;
        int ch;
        ++index;
        while ((ch = getchar()) != EOF && ch != '\n') {
            if (ch == 0) { reason = "syntax"; goto invalid; }
            if (used >= sizeof line - 1) { reason = "line too long"; goto invalid; }
            line[used++] = (char)ch;
        }
        if (ch == EOF && !used) break;
        if (used && line[used - 1] == '\r') --used;
        line[used] = 0;
        reason = used > 79 ? "line too long" : execute(&s, line, &edges);
        if (reason) goto invalid;
        if (trace) {
            /* Only validated ASCII commands can reach this output. */
            printf("{\"seq\":%lu,\"input\":\"%s\",\"edges\":[", index, line);
            for (unsigned i=0; i<edges.count; ++i) {
                Transition edge = edges.edges[i];
                printf("%s{\"ms\":\"%" PRIu64 "\",\"from\":\"%s\",\"to\":\"%s\"}",
                       i ? "," : "", edge.at_ms, phase_name(edge.from), phase_name(edge.to));
            }
            printf("],\"phase\":\"%s\",\"ms\":\"%" PRIu64 "\",\"remaining_ms\":\"%" PRIu64
                   "\",\"starts\":\"%" PRIu64 "\",\"wakes\":\"%" PRIu64 "\"}\n",
                   phase_name(s.phase),s.now_ms,s.remaining_ms,s.starts,s.wakes);
        } else
        printf("{\"ms\":%" PRIu64 ",\"phase\":\"%s\",\"remaining_ms\":%" PRIu64
               ",\"starts\":%" PRIu64 ",\"wakes\":%" PRIu64 "}\n",
               s.now_ms, phase_name(s.phase), s.remaining_ms, s.starts, s.wakes);
        if (fflush(stdout) != 0) return 1;
    }
    if (ferror(stdin)) return 1;
    if (trace && (printf("{\"complete\":true,\"steps\":%lu}\n", index-1)<0 || fflush(stdout)!=0)) return 1;
    return 0;
invalid:
    fprintf(stderr, "invalid input or overflow on line %lu: %s\n", index, reason);
    return 2;
}
