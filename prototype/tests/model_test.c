#include "model.h"
#include <stdio.h>
#define CHECK(x) do { if (!(x)) { fprintf(stderr, "line %d: %s\n", __LINE__, #x); return 1; } } while (0)

int main(void)
{
    Model s = model_new(3, 5);
    CHECK(model_apply(&s, IGNITION_ON, 0));
    CHECK(model_apply(&s, IGNITION_OFF, 0));
    CHECK(model_apply(&s, ADVANCE, 2));
    CHECK(model_apply(&s, IGNITION_OFF, 0) && s.remaining_ms == 1);
    CHECK(model_apply(&s, IGNITION_ON, 0) && s.wakes == 0 && s.starts == 1);
    CHECK(model_apply(&s, IGNITION_OFF, 0));
    CHECK(model_apply(&s, ADVANCE, 3) && s.phase == SLEEPING && s.remaining_ms == 5);
    CHECK(model_apply(&s, IGNITION_ON, 0) && s.wakes == 1);
    CHECK(!model_apply(&s, ADVANCE, UINT64_MAX) && s.now_ms == 5);
    CHECK(!model_apply(&s, IGNITION_OFF, 1) && s.phase == ACTIVE);
    CHECK(!model_apply(NULL, ADVANCE, 0));
    s = model_new(0, 0);
    CHECK(model_apply(&s, IGNITION_ON, 0));
    CHECK(model_apply(&s, IGNITION_OFF, 0) && s.phase == OFF);
    for (unsigned g=0; g<8; ++g) for (unsigned t=0; t<8; ++t) {
        for (unsigned n=0; n<20; ++n) {
            s = model_new(g,t);
            CHECK(model_apply(&s, IGNITION_ON, 0));
            CHECK(model_apply(&s, IGNITION_OFF, 0));
            CHECK(model_apply(&s, ADVANCE, n));
            CHECK(s.phase == (n<g ? GRACE : n<g+t ? SLEEPING : OFF));
            CHECK(s.remaining_ms == (n<g ? g-n : n<g+t ? g+t-n : 0));
        }
    }
    return 0;
}
