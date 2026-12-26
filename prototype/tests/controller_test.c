/* Input, link and controller behavior. Reference frames come from Python zlib and a
 * separately written COBS encoder in this repository's emulator test. */
#include "controller.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#define CHECK(x) do { if (!(x)) { fprintf(stderr,"line %d: %s\n",__LINE__,#x); exit(1); } } while(0)

static void clock_and_filter(void)
{
    Clock c={0,65530};
    CHECK(clock_read(&c,65535)==5 && clock_read(&c,4)==10 && clock_read(&c,4)==10);
    CHECK(clock_read(&c,3)==65545); /* A full lap less one. */
    c=(Clock){0,0};
    uint64_t wide=0;
    for (unsigned i=0;i<200000;i++) {
        wide+=(i*7919U)%65536U;
        CHECK(clock_read(&c,(uint16_t)wide)==(uint32_t)wide);
    }

    Filter f;
    filter_init(&f,false,20,0xfffffff0U);
    CHECK(!filter_sample(&f,0xfffffff8U,true));   /* Crosses tick rollover. */
    CHECK(!filter_sample(&f,11,true) && filter_sample(&f,12,true) && f.level);
    CHECK(!filter_sample(&f,13,true));            /* Reported once. */
    for (uint32_t t=20;t<200;t+=5) CHECK(!filter_sample(&f,t,(t/5)%2)); /* Bounce. */
    CHECK(f.level && f.rejected==18);
    CHECK(!filter_sample(&f,200,false) && !filter_sample(&f,219,false));
    CHECK(filter_sample(&f,220,false) && !f.level);
    filter_init(&f,false,0,0);
    CHECK(filter_sample(&f,0,true) && filter_sample(&f,0,false));
}

static void queue(void)
{
    InputQueue q;
    InputEvent e;
    queue_init(&q);
    q.head=q.tail=UINT32_MAX-5U; /* Index rollover. */
    CHECK(!queue_pop(&q,&e));
    for (unsigned round=0;round<3;round++) {
        for (unsigned i=0;i<INPUT_CAPACITY;i++)
            CHECK(queue_push(&q,(InputEvent){i,INPUT_BYTE,(uint8_t)i}));
        CHECK(!queue_push(&q,(InputEvent){99,INPUT_LEVEL,1}) && q.lost==round+1);
        for (unsigned i=0;i<INPUT_CAPACITY;i++)
            CHECK(queue_pop(&q,&e) && e.tick==i && e.value==i && e.kind==INPUT_BYTE);
        CHECK(!queue_pop(&q,&e));
    }
}

static bool feed(LinkParser *p, const uint8_t *data, unsigned n, LinkMessage *m)
{
    bool got=false;
    for (unsigned i=0;i<n;i++) if (link_feed(p,data[i],m)) { CHECK(!got); got=true; }
    return got;
}

static const uint8_t READY_1_1[LINK_FRAME]=
    {0x04,0x01,0x01,0x01,0x01,0x01,0x02,0x01,0x01,0x01,0x05,0xf0,0x70,0x25,0x6f,0x00};

static void link(void)
{
    uint8_t frame[LINK_FRAME], bad[LINK_FRAME];
    LinkParser p;
    LinkMessage m;
    link_init(&p);
    link_encode((LinkMessage){1,1,LINK_READY},frame);
    CHECK(!memcmp(frame,READY_1_1,sizeof frame));
    static const uint32_t words[]={0,1,0xff,0x100,0x01020304,0x80000000,UINT32_MAX};
    for (unsigned i=0;i<7;i++) for (unsigned j=0;j<7;j++) {
        link_encode((LinkMessage){words[i],words[j],LINK_ACK},frame);
        for (unsigned k=0;k<LINK_FRAME-1;k++) CHECK(frame[k]);
        CHECK(feed(&p,frame,LINK_FRAME,&m) && m.session==words[i] && m.token==words[j] && m.kind==LINK_ACK);
        /* Every single-bit error, every missing byte and every early delimiter. */
        for (unsigned bit=0;bit<LINK_FRAME*8;bit++) {
            memcpy(bad,frame,sizeof bad);
            bad[bit/8]^=(uint8_t)(1U<<(bit%8));
            CHECK(!feed(&p,bad,LINK_FRAME,&m));
            feed(&p,(const uint8_t *)"",1,&m);
        }
        for (unsigned k=0;k<LINK_FRAME-1;k++) {
            CHECK(!feed(&p,frame,k,&m) && !feed(&p,frame+k+1,LINK_FRAME-k-1,&m));
            CHECK(!feed(&p,frame,k,&m) && !feed(&p,(const uint8_t *)"",1,&m));
            CHECK(feed(&p,frame,LINK_FRAME,&m)); /* Resynchronizes at once. */
        }
    }
    uint32_t corrupt=p.corrupt;
    for (unsigned i=0;i<1000;i++) CHECK(!link_feed(&p,0x55,&m)); /* Bounded storage. */
    CHECK(!link_feed(&p,0,&m) && p.corrupt==corrupt+1);
    CHECK(!link_feed(&p,0,&m) && p.corrupt==corrupt+1);
    CHECK(feed(&p,frame,LINK_FRAME,&m));
    /* Trailing bytes make an otherwise valid frame too long. */
    CHECK(!feed(&p,frame,LINK_FRAME-1,&m) && !link_feed(&p,7,&m) && !link_feed(&p,0,&m));
    static const uint8_t version2[LINK_FRAME]=
        {0x04,0x02,0x01,0x01,0x01,0x01,0x02,0x01,0x01,0x01,0x05,0xf3,0xcb,0x12,0x84,0x00};
    CHECK(!feed(&p,version2,LINK_FRAME,&m) && p.unsupported==1);
}

static void message(Controller *c, uint32_t tick, uint8_t kind, uint32_t session, uint32_t token)
{
    uint8_t frame[LINK_FRAME];
    link_encode((LinkMessage){session,token,kind},frame);
    for (unsigned i=0;i<LINK_FRAME;i++) controller_event(c,(InputEvent){tick,INPUT_BYTE,frame[i]});
}

static void level(Controller *c, uint32_t tick, uint8_t value)
{
    controller_event(c,(InputEvent){tick,INPUT_LEVEL,value});
}

static void expect(Controller *c, uint32_t tick, uint8_t kind, uint32_t token)
{
    uint8_t frame[LINK_FRAME];
    LinkParser p;
    LinkMessage m;
    link_init(&p);
    CHECK(controller_poll(c,tick,frame) && feed(&p,frame,LINK_FRAME,&m));
    CHECK(m.kind==kind && m.token==token && m.session==c->session);
}

static void controller(void)
{
    Controller c;
    Retained r={0,0,0,0};
    SupPolicy p={1000,100,300,5000};
    uint8_t frame[LINK_FRAME];
    CHECK(!controller_init(&c,p,&r,0,20,50,0) && !controller_init(&c,p,&r,7,20,0,0));
    CHECK(!controller_init(&c,p,0,7,20,50,0));
    CHECK(controller_init(&c,p,&r,7,20,50,0));
    level(&c,0,1); level(&c,10,0); level(&c,15,1);
    CHECK(c.sup.phase==SUP_OFF && !controller_poll(&c,30,frame));
    level(&c,35,1);
    CHECK(c.sup.phase==SUP_BOOT);
    expect(&c,35,LINK_NEED_READY,1);
    CHECK(!controller_poll(&c,84,frame));       /* Repeats at the interval, not before. */
    expect(&c,85,LINK_NEED_READY,1);
    message(&c,90,LINK_READY,6,1);
    CHECK(c.foreign==1 && c.sup.phase==SUP_BOOT); /* Reply to an earlier controller run. */
    message(&c,90,LINK_READY,7,0);
    message(&c,90,LINK_NEED_READY,7,1);
    CHECK(c.rx.unsupported==2 && c.sup.phase==SUP_BOOT);
    message(&c,91,LINK_READY,7,1);
    CHECK(c.sup.phase==SUP_ACTIVE && r.phase==SUP_ACTIVE && !controller_poll(&c,91,frame));
    message(&c,92,LINK_READY,7,1);              /* Duplicate reply is harmless. */
    CHECK(c.sup.phase==SUP_ACTIVE && c.sup.stale==1);
    message(&c,95,LINK_RESTART,0,55);
    message(&c,96,LINK_RESTART,0,55);
    CHECK(c.sup.token==2);                      /* One restart, although announced twice. */
    message(&c,97,LINK_READY,7,2);
    level(&c,100,0); level(&c,120,0);
    CHECK(c.sup.phase==SUP_GRACE);
    CHECK(!controller_poll(&c,219,frame));
    expect(&c,220,LINK_NEED_SLEEP,3);
    level(&c,225,1); level(&c,245,1);           /* Ignition returns while waiting. */
    message(&c,246,LINK_ACK,7,3);
    CHECK(c.sup.phase==SUP_RESUME && !c.sup.wakes);
    expect(&c,246,LINK_NEED_READY,4);           /* New request is sent immediately. */
    message(&c,250,LINK_READY,7,4);
    level(&c,300,0); level(&c,320,0);
    expect(&c,420,LINK_NEED_SLEEP,5);
    message(&c,430,LINK_ACK,7,5);
    CHECK(c.sup.phase==SUP_SLEEP && !controller_poll(&c,430,frame));
    CHECK(!controller_poll(&c,429,frame) && c.gaps==1 && c.sup.now==430);

    CHECK(controller_init(&c,p,&r,8,0,50,0));   /* An unanswered request times out. */
    level(&c,0,1);
    unsigned sent=0;
    for (uint32_t t=0;t<=1200;t++) sent+=controller_poll(&c,t,frame);
    CHECK(sent==20 && c.sup.phase==SUP_DEGRADED && c.sup.timeouts==1);
}

static void retained(void)
{
    Retained r;
    memset(&r,0xa5,sizeof r);
    ResetEvidence e=retained_start(&r);
    CHECK(!e.warm && !e.phase_known && e.session==1);
    e=retained_start(&r);
    CHECK(e.warm && e.phase_known && e.phase==SUP_OFF && e.session==2);
    r.phase=SUP_ACTIVE; r.phase_inverse=~(uint32_t)SUP_ACTIVE;
    e=retained_start(&r);
    CHECK(e.phase_known && e.phase==SUP_ACTIVE && e.session==3);
    r.phase=SUP_SLEEP; /* Reset between the two writes. */
    e=retained_start(&r);
    CHECK(e.warm && !e.phase_known && e.session==4);
    r.phase=99; r.phase_inverse=~UINT32_C(99);
    CHECK(!retained_start(&r).phase_known);
    r.boots^=1U;
    CHECK(!retained_start(&r).warm);
    r.boots=UINT32_MAX; r.boots_inverse=0;
    e=retained_start(&r);
    CHECK(e.warm && e.session==1); /* Differs from the previous session. */
    memset(&r,0,sizeof r);
    CHECK(!retained_start(&r).warm);
}

int main(void)
{
    clock_and_filter();
    queue();
    link();
    controller();
    retained();
    puts("clock, filter, queue, link, controller and reset evidence cases passed");
    return 0;
}
