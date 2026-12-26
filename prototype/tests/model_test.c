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
    Changes edges = {.count=0};
    s = model_new(0,0);
    CHECK(model_step(&s, IGNITION_ON, 0, &edges));
    CHECK(model_step(&s, IGNITION_OFF, 0, &edges) && edges.count == 3);
    CHECK(edges.edges[0].to == GRACE && edges.edges[1].to == SLEEPING && edges.edges[2].to == OFF);
    s.phase = SLEEPING;
    CHECK(!model_valid(&s) && !model_step(&s, ADVANCE, 1, &edges));
    CHECK(edges.count == 3 && s.now_ms == 0);
    s = model_new(1,2);
    s.starts = UINT64_MAX;
    CHECK(!model_step(&s, IGNITION_ON, 0, &edges) && s.phase == OFF);
    s = model_new(1,2);
    CHECK(model_step(&s, IGNITION_ON, 0, &edges));
    CHECK(model_step(&s, IGNITION_OFF, 0, &edges));
    CHECK(model_step(&s, ADVANCE, 1, &edges) && edges.count == 1);
    s.wakes = UINT64_MAX;
    CHECK(!model_step(&s, IGNITION_ON, 0, &edges) && s.phase == SLEEPING);
    CHECK(model_try(&s, IGNITION_ON, 0, &edges) == MODEL_COUNTER_FULL);
    CHECK(model_try(&s, ADVANCE, UINT64_MAX, &edges) == MODEL_TIME_OVERFLOW);
    CHECK(model_try(&s, IGNITION_OFF, 1, &edges) == MODEL_BAD_INPUT);
    CHECK(model_try(&s, (Event)9, 0, &edges) == MODEL_BAD_INPUT);
    s.remaining_ms = 0;
    CHECK(model_try(&s, ADVANCE, 0, &edges) == MODEL_BAD_STATE);
    return 0;
}
