#include "supervisor.h"
#include <stdio.h>
#define CHECK(x) do { if (!(x)) { fprintf(stderr,"line %d: %s\n",__LINE__,#x); return 1; } } while(0)
#define SEND(t,e,id,r) CHECK(sup_input(&s,t,e,id)==r)
int main(void)
{
    Supervisor s;
    SupEdge edge;
    SupPolicy p = {10,3,5,20};
    CHECK(sup_init(&s,p,0));
    SEND(0,SUP_ON,0,SUP_OK);
    SEND(1,SUP_READY,1,SUP_OK);
    SEND(2,SUP_OFF_INPUT,0,SUP_OK);
    SEND(4,SUP_OFF_INPUT,0,SUP_IGNORED);
    SEND(5,SUP_TICK,0,SUP_OK);
    CHECK(s.phase==SUP_PENDING && s.token==2);
    SEND(6,SUP_ON,0,SUP_OK);
    SEND(7,SUP_ACK,2,SUP_STALE);
    SEND(7,SUP_READY,3,SUP_OK);
    CHECK(s.phase==SUP_ACTIVE && s.wakes==0 && s.stale==1);
    SEND(8,SUP_OFF_INPUT,0,SUP_OK);
    SEND(11,SUP_ACK,2,SUP_STALE);
    SEND(12,SUP_ACK,4,SUP_OK);
    SEND(13,SUP_ACK,4,SUP_STALE);
    CHECK(s.phase==SUP_SLEEP && s.remaining==19);
    SEND(15,SUP_ON,0,SUP_OK);
    SEND(16,SUP_READY,5,SUP_OK);
    CHECK(s.wakes==1 && s.starts==1);
    SEND(17,SUP_HOST_RESTART,0,SUP_OK);
    SEND(18,SUP_READY,5,SUP_STALE);
    SEND(27,SUP_READY,6,SUP_STALE);
    CHECK(s.phase==SUP_DEGRADED && s.timeouts==1);
    SEND(28,SUP_HOST_RESTART,0,SUP_OK);
    SEND(29,SUP_READY,7,SUP_OK);
    SEND(30,SUP_OFF_INPUT,0,SUP_OK);
    SEND(38,SUP_ACK,8,SUP_STALE);
    CHECK(s.phase==SUP_DEGRADED && s.timeouts==2);
    CHECK(s.count==SUP_HISTORY && s.lost>0);
    CHECK(sup_edge(&s,SUP_HISTORY-1,&edge) && edge.tick==38 && edge.cause==CAUSE_TIMEOUT);
    CHECK(!sup_edge(&s,SUP_HISTORY,&edge));
    SEND(37,SUP_TICK,0,SUP_CLOCK_GAP);
    SEND(39,SUP_READY,0,SUP_BAD_INPUT);
    CHECK(s.now==38);
    CHECK(sup_init(&s,p,UINT32_MAX-3U));
    SEND(UINT32_MAX-2U,SUP_ON,0,SUP_OK);
    SEND(1,SUP_READY,1,SUP_OK);
    SEND(2,SUP_OFF_INPUT,0,SUP_OK);
    SEND(6,SUP_ACK,2,SUP_OK);
    SEND(26,SUP_ON,0,SUP_OK);
    CHECK(s.starts==2 && !s.wakes && s.phase==SUP_BOOT);
    CHECK(sup_edge(&s,5,&edge) && edge.to==SUP_OFF && edge.tick==26);
    p.grace_ms=0;
    p.retention_ms=0;
    CHECK(sup_init(&s,p,0));
    SEND(0,SUP_ON,0,SUP_OK);
    SEND(0,SUP_OFF_INPUT,0,SUP_OK);
    SEND(0,SUP_ACK,2,SUP_OK);
    CHECK(s.phase==SUP_OFF && s.count==5);
    s.token=UINT32_MAX;
    SEND(1,SUP_ON,0,SUP_OK);
    CHECK(s.phase==SUP_DEGRADED);
    p.response_ms=0;
    CHECK(!sup_init(&s,p,0));
    return 0;
}
