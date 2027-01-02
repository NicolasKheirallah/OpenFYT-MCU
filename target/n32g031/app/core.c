#include "call_policy.h"
#include "audio.h"
#include "core_internal.h"
#include "power_mgr.h"
#include <stddef.h>

static const char *build_version;
#if defined(__arm__)
#define GAP_TABLES __attribute__((section(".rodata.src_map.tables")))
#else
#define GAP_TABLES
#endif
/* Bounded candidate work per parse call, so a malformed 88 55 flood cannot stall a tick. */
enum { PARSE_CANDIDATES = 8, PARSE_WORK = 2048 };
/* Opt-in limit: 0 disables the host-not-ready recovery. */
#ifndef OPENFYT_HOST_READY_LIMIT_MS
#define OPENFYT_HOST_READY_LIMIT_MS 0
#endif
#ifndef OPENFYT_HOST_READY_PROMPT_MS
#define OPENFYT_HOST_READY_PROMPT_MS 3000
#endif

void *memcpy(void *restrict, const void *restrict, size_t);
void *memset(void *, int, size_t);
/* Source and destination overlap. Only shift toward the front of the buffer. */
APART static void discard_prefix(uint8_t *data, unsigned skip, unsigned remaining) {
    for(unsigned i=0;i<remaining;++i) data[i]=data[i+skip];
}
static uint8_t apart(uint8_t a, uint8_t b) { return a>b ? a-b : b-a; }

void policy_default(Policy *p) {
    *p=(Policy){.rgb={NONE,NONE,NONE}};
}
void can_config_default(CanConfig *cfg) {
    *cfg=(CanConfig){0};
}
void power_limits_default(PowerPolicy *p) {
    p->low_hyst_adc=p->low_shut_mv_lo=p->low_shut_mv_hi=p->low_rec_mv_lo=p->low_rec_mv_hi=0;
    /* STOCK has no calibration. The one that is kept makes it a custom policy. */
    if(p->cal_flags && !p->version) { p->version=PWR_POLICY_VER; p->profile=PWR_PROF_CUSTOM; }
}
/* AA90 preserves the host policy, key modes and schedule. */
APART static void reset_fields(Settings *s) {
    memset((uint8_t *)s->steering,NONE,sizeof s->steering);
#if PLATFORM_L6315
    memset(s->extra_steering,NONE,sizeof s->extra_steering);
#endif
    memset((uint8_t *)s->panel,NONE,sizeof s->panel);
    s->protocol[0]=s->protocol[1]=s->can_opt=0;
    s->mask=0x40; s->bits[0]=0; s->bits[1]=0x20;
    s->lines=(uint8_t)(s->lines&LINE_STEER_OPT);
    s->tuple[0]=2; s->tuple[1]=0; s->tuple[2]=0; s->tuple[3]=0xff;
    s->vcom=0x32; s->avdd=0;
    s->threshold[0]=s->threshold[1]=0;
}
void settings_default(Settings *s) {
    memset((uint8_t *)s,0,sizeof *s);
    reset_fields(s);
    s->window[0]=19; s->window[2]=7; s->baud[1]=0x96;
    policy_default(&s->policy);
    can_config_default(&s->can_cfg);
}
static uint32_t baud_of(const uint8_t *b) { return (uint32_t)b[0]<<16|(uint32_t)b[1]<<8|b[2]; }
static bool baud_ok(uint32_t baud) { return baud>=1200 && baud<=921600; }
static bool policy_valid(const Policy *p) {
    static const uint8_t lim[sizeof(Policy)]={
        SUPPLY_LOW_MAX, SUPPLY_OK_MAX, 100, 120, 120, 120, 255, 255,
        100, 50, 100, 50, 255, 255, 255, 100,
        POLICY_GAMMA|POLICY_CRANK_MUTE|POLICY_HW_RECOVERY|POLICY_BUS_CHECK|POLICY_AMP_ALWAYS_ON|POLICY_REV_MUTE|POLICY_DBL_DELAY|POLICY_HOST_PROMPT,
        50, 50, 100, 50, 4, 255, 150
    };
    const uint8_t *raw=(const uint8_t *)p;
    for(unsigned i=0;i<sizeof lim;++i) if(raw[i]>lim[i]) return false;
    if(p->fan_on_c && p->fan_off_c>p->fan_on_c) return false;
    uint8_t lo=p->low_off ? p->low_off : SUPPLY_LOW;
    uint8_t hi=p->low_on ? p->low_on : SUPPLY_OK;
    return lo<hi;
}
static bool macro_valid(const uint8_t *m) {
    if(!m[2]) return true;
    return m[0]<KEYS && m[1] && m[1]<=TRIGGER_DOUBLE && m[2]<=MACRO_REMAP &&
        (m[2]!=MACRO_REMAP || m[3]<KEYS) && (m[2]!=MACRO_VCOM || m[3]<=100) &&
        (m[2]!=MACRO_FAN || m[3]<=1);
}
CLANG_INLINE static bool can_rule_valid(const uint8_t *r) {
    if(!r[5]) return true;
    return r[0]<=CAN_PROF_MAX && r[2]<16 && r[5]<=CAN_SIG_NIGHT_PANEL && r[7]<=3 &&
        (r[5]!=CAN_SIG_SWC || r[6]<KEYS);
}
CLANG_INLINE static bool can_head_valid(const uint8_t *cc) {
    return cc[0]<=CAN_PROF_MAX && cc[1]<=CAN_UART_8N2 && cc[2]<=200 &&
        !(cc[3] & ~CAN_FLAGS_ALL) && cc[5]<=200;
}
bool settings_valid(const Settings *s) {
    if(s->vcom>100 || s->avdd>3 || !baud_ok(baud_of(s->baud))) return false;
    if(s->window[0]>23 || s->window[2]>23 || s->window[1]>59 || s->window[3]>59) return false;
    if(!policy_valid(&s->policy) || !audio_options_valid(&s->audio) ||
       !power_policy_valid(&s->power_cfg,&s->policy)) return false;
    if(FEATURE_MACROS) for(unsigned i=0;i<MACROS;++i) if(!macro_valid((const uint8_t *)&s->macros[i])) return false;
    if(!FEATURE_CAN) return true;
    if(!can_head_valid((const uint8_t *)&s->can_cfg)) return false;
    for(unsigned i=0;i<CAN_RULES;++i) if(!can_rule_valid((const uint8_t *)&s->can_cfg.rules[i])) return false;
    for(unsigned i=0;i<CAN_FILTERS;++i) if(s->can_cfg.filters[i].action>CAN_FILT_DROP) return false;
    return true;
}
void log_event(Core *c, uint8_t code, uint8_t arg) {
    uint32_t up=c->now/1000;
    uint8_t h=c->event_head;
    /* A run of the same sound event keeps its first and latest entry, so that a much used
     * mute key cannot push faults and restarts out of the log. */
    if((code==EVT_AMP || code==EVT_MUTE) && c->event_count>1) {
        unsigned prev=h ? h-1u : EVENTS_MAX-1u;
        unsigned prev2=prev ? prev-1u : EVENTS_MAX-1u;
        EventLog *last=&c->events[prev];
        if(last->code==code && c->events[prev2].code==code) {
            last->up_s=up; last->arg=arg;
            return;
        }
    }
    c->events[h]=(EventLog){up,code,arg,c->pm.logical,c->pm.adc_filt};
    c->event_head=(uint8_t)(h+1u==EVENTS_MAX ? 0u : h+1u);
    if(c->event_count<EVENTS_MAX) ++c->event_count;
}

/* A frame that does not fit is dropped whole and counted. */
APART static void tx_put(Core *c, uint8_t value) {
    c->tx[c->tx_head++%TX_SIZE]=value;
}
/* Keep the running XOR across segments. The caller reserves the entire frame first. */
APART static uint8_t append_bytes(Core *c, uint8_t check, const uint8_t *data, unsigned n) {
    while(n--) {
        uint8_t value=*data++;
        c->tx[c->tx_head++%TX_SIZE]=value;
        check^=value;
    }
    return check;
}
APART static int begin_frame(Core *c, uint8_t op, unsigned length) {
    unsigned used=(uint16_t)(c->tx_head-c->tx_tail);
    /* Toolkit module 8 delivers only opcode 1F to callback 503. Leave stock events alone. */
    unsigned prefix=c->native_reply && op>=0xF0 && op<=0xF6 ? 8u : 4u;
    unsigned flen=length+prefix-3u;     /* Excludes the sync and length bytes. */
    if(TX_SIZE-used<flen+5u) { ++c->dropped; return -1; }
    uint8_t header[]={0x88,0x55,(uint8_t)(flen>>8),(uint8_t)flen,0x1F,'O','F',1};
    /* The sync bytes XOR to 0xDD and are excluded from the checksum. */
    uint8_t check=append_bytes(c,0xDD,header,prefix);
    tx_put(c,op);
    return check^op;
}
APART static void send_prefixed(Core *c, uint8_t op, const uint8_t *head, unsigned hlen, const void *body, unsigned blen) {
    int sum=begin_frame(c,op,hlen+blen);
    if(sum<0) return;
    uint8_t check=append_bytes(c,(uint8_t)sum,head,hlen);
    tx_put(c,append_bytes(c,check,body,blen));
}
APART static void send(Core *c, uint8_t op, const uint8_t *data, unsigned length) { send_prefixed(c,op,0,0,data,length); }
APART uint8_t *core_be16(uint8_t *to, uint32_t v) { *to++=(uint8_t)(v>>8); *to++=(uint8_t)v; return to; }
APART uint8_t *core_be32(uint8_t *to, uint32_t v) { return core_be16(core_be16(to,v>>16),v); }
APART void core_sat_inc16(uint16_t *v) { if(*v<UINT16_MAX) ++*v; }
static uint8_t *put_be16(uint8_t *to, uint32_t v) { return core_be16(to,v); }
static uint8_t *put_be32(uint8_t *to, uint32_t v) { return core_be32(to,v); }
APART uint8_t *core_pack(const Core *c, uint8_t *to, const uint16_t *list, unsigned count) {
    for(;count;--count,++list) {
        const void *from=(const uint8_t *)c+(*list&0x1FFFu);
        unsigned kind=*list>>13;
        uint32_t v=*(const uint8_t *)from;
        /* Bytes first: audio_record packs 18 of them every millisecond. */
        if(kind!=AS_8) {
            v=kind==AS_16 || kind==AS_CAP8 ? *(const uint16_t *)from : *(const uint32_t *)from;
            uint32_t most=kind==AS_CAP8 ? UINT8_MAX : UINT16_MAX;
            if(kind>=AS_CAP16 && v>most) v=most;
            if(kind==AS_32) to=put_be16(to,v>>16);
            if(kind!=AS_CAP8) { to=put_be16(to,v); continue; }
        }
        *to++=(uint8_t)v;
    }
    return to;
}
__attribute__((always_inline)) static inline void send1(Core *c, uint8_t op, uint8_t a) { send(c,op,&a,1); }
APART static void send2(Core *c, uint8_t op, uint8_t a, uint8_t b) { send(c,op,(uint8_t[]){a,b},2); }
APART static void send3(Core *c, uint8_t op, uint8_t a, uint8_t b, uint8_t d) { send(c,op,(uint8_t[]){a,b,d},3); }
void event(Core *c, uint8_t a, uint8_t b, uint8_t d) {
#ifdef OPENFYT_STOCK_SIZE
    /* Keep the three event bytes local instead of stacking a fifth argument. */
    send(c,1,(uint8_t[]){a,b,d},3);
#else
    send3(c,1,a,b,d);
#endif
}
APART void ev(Core *c, uint8_t b, uint8_t d) { event(c,0,b,d); }
APART void ev0(Core *c, uint8_t d) { ev(c,0,d); }
/* A reply of one sub-code and a block of memory. */
__attribute__((always_inline)) static inline void send_block(Core *c, uint8_t op, uint8_t sub, const void *data, unsigned length) { send_prefixed(c,op,&sub,1,data,length); }
CLANG_INLINE static void send_text(Core *c, uint8_t op, const char *text) {
    unsigned length=0;
    while(length<64 && text[length]) ++length;
    send(c,op,(const uint8_t *)text,length);
}
int core_host_tx(Core *c) { return c->tx_head==c->tx_tail ? -1 : c->tx[c->tx_tail++%TX_SIZE]; }
/* Starts the time and the counts for one speed. */
STOCK_GCC_APART(static) void bus_probe_arm(Core *c) {
    c->bus_probe_at=c->now;
    c->bus_probe_fe0=c->health.bus_fe;
    c->bus_probe_valid0=c->bus_valid_frames;
    c->bus_probe_queried=false;
}
bool core_baud_due(const Core *c) {
    return !c->baud_hold || c->baud_q_tail==c->baud_q_head || c->bus_tail==c->baud_mark[c->baud_q_tail];
}
void core_baud_applied(Core *c) {
    if(!c->baud_hold) { c->baud_q_head=c->baud_q_tail=0; return; }
    if(c->baud_q_tail!=c->baud_q_head) c->baud_q_tail=(uint8_t)((c->baud_q_tail+1)%BAUD_QUEUE);
    c->baud_hold=(c->baud_q_tail!=c->baud_q_head);
    if(FEATURE_CAN && FEATURE_CAN_AUTOBAUD && c->bus_probe_state==1 && !c->baud_hold) bus_probe_arm(c);
}
int core_bus_tx(Core *c) {
    uint16_t tail=c->bus_tail;
    if(c->bus_head==tail || (c->baud_hold && c->baud_q_tail!=c->baud_q_head && tail==c->baud_mark[c->baud_q_tail]))
        return -1;
    uint8_t byte=c->bus_tx[tail&(BUS_SIZE-1)];
    compiler_barrier();
    c->bus_tail=(uint16_t)(tail+1u);
    ++c->bus_sent;
    return byte;
}
void core_bus_swd_dropped(Core *c) {
    if(c->bus_sent) --c->bus_sent;
    core_sat_inc16(&c->bus_tx_swd_dropped);
}

static void changed(Core *c) {
    c->dirty=true; c->dirty_at=c->now;
#if PLATFORM_L6315
    memset(c->wheel_sample,NONE,CHANNELS);
#endif
}
static void put(Core *c, uint8_t *field, uint8_t value) {
    if(*field!=value) { *field=value; changed(c); }
}
APART static void put_bit(Core *c, uint8_t *field, uint8_t bit, bool on) {
    put(c,field,(uint8_t)(on ? *field|bit : *field&~bit));
}
/* Writing what is stored already must not cost a flash erase. */
static void put_all(Core *c, void *field, const void *value, unsigned n) {
    uint8_t *to=field; const uint8_t *from=value;
    while(n--) put(c,to++,*from++);
}
static void put_fill(Core *c, void *field, uint8_t value, unsigned n) {
    uint8_t *to=field;
    while(n--) put(c,to++,value);
}
/* -- Sound and switched lines ----------------------------------------- */
/* Silence is immediate. Sound returns once the host is up and has not asked for silence. */
void silence(Core *c, uint8_t why) { c->silent=true; c->sound_due=false; c->quiet_why=why; }
static void sound(Core *c, uint32_t delay) {
    if(!c->sound_due || (int32_t)(c->now+delay-c->sound_at)>0) c->sound_at=c->now+delay;
    c->sound_due=true;
}
/* Timed PA13 interruptions share the latest release deadline. Preserve the
 * winning cause for diagnostics. Power loss and explicit A2 still take priority. */
static void quiet_for(Core *c, uint8_t why, uint32_t duration) {
    if(!c->silent || !c->sound_due || (int32_t)(c->now+duration-c->sound_at)>=0) {
        c->quiet_why=why;
        c->sound_at=c->now+duration;
    }
    c->silent=c->sound_due=true;
}
/* Stock PA13 hold: 100 ms ticks, only extended by timer_arm, released when it and silence are zero. */
static void timer_arm(Core *c, uint8_t ticks) {
    if(ticks>c->mute_timer) c->mute_timer=ticks;
    c->mute_armed=true;
}
static void mute_arm(Core *c, uint8_t ticks, uint8_t why) {
    if(!c->silent || c->quiet_why==QUIET_START || c->quiet_why==QUIET_PULSE) c->quiet_why=why;
    c->silent=true;
    timer_arm(c,ticks);
}
static void pa13_pulse(Core *c, uint8_t ticks) {
    /* Even zero asserts the pin until the next eligible release pass. */
    mute_arm(c,ticks,QUIET_PULSE);
}
static bool line(const Core *c, uint8_t bit) { return c->set.lines&bit; }
void amp_off(Core *c) { c->amp_session=c->amp_due=c->amp_want=false; }
void antenna(Core *c, bool on) { c->out.antenna=on && line(c,LINE_ANTENNA) ? PIN_HIGH : PIN_LOW; }
/* 1 lets the host show video. Fail-closed: require wire AND any active CAN/host handbrake to say parked. */
static uint8_t brake_state(const Core *c) {
    if(!line(c,LINE_HANDBRAKE)) return 1;
    bool parked=c->handbrake;
    if(c->veh_host_valid) parked=parked && ((c->veh_host_flags&VEH_HANDBRAKE)!=0);
    if(c->can_handbrake_valid) parked=parked && c->can_handbrake;
    return parked ? 1 : 0;
}
APART static void brake_report(Core *c) { ev(c,6,brake_state(c)); }
static void can_levels_clear(Core *c) {
    c->can_reverse=c->can_night=c->can_handbrake=c->can_handbrake_valid=c->can_door_driver=false;
    c->can_night_panel=c->night_dark=false;
    c->can_pdc_level=0;
}
CLANG_NOINLINE static void can_key_clear(Core *c) { c->can_swc_latched=false; c->can_swc_key=NONE; }
/* Forgets which door and key were last seen, so that the next frame counts as a change. */
static void can_edges_clear(Core *c) { can_key_clear(c); c->can_door_prev=false; }
STOCK_GCC_APART(CLANG_INLINE static) void can_signals_clear(Core *c) { can_levels_clear(c); can_edges_clear(c); }
static void bus_update_flags(Core *c) {
    bool hf=false, hr=false;
    for(unsigned i=0;i<CAN_FILTERS;++i) if(FEATURE_CAN_FILTERS && can_cfg(c)->filters[i].action) hf=true;
    for(unsigned i=0;i<CAN_RULES;++i) if(FEATURE_CAN_RULES && can_cfg(c)->rules[i].target) hr=true;
    c->bus_has_filters=hf; c->bus_has_rules=hr;
}
/* Stock 0x080074D4: with 97 on, PC13 follows the time window only; otherwise PB11. */
static bool in_window(const Core *c);
static bool panel_request(const Core *c) {
    return c->panel_keep ? in_window(c) : c->illumination_filter.stable;
}
/* With 0C 0F 01 only C7 and C6 switch it. A change that was due waits until the option is cleared. */
static bool panel_fixed(const Core *c) { return c->set.bits[1]&0x80; }
void panel_refresh(Core *c) {
    c->panel_due=panel_fixed(c);
    if(c->panel_due) return;
    c->panel_host=c->panel_wish=panel_request(c);
    ev(c,c->panel_host ? 0x13 : 0x12,0);
}
APART void off_report(Core *c) { ev(c,0x88,0); }
static void acc_event(Core *c, bool active) { ev0(c,active ? 0x31 : 0x32); }
void report_acc(Core *c) {
    send3(c,0x0A,c->set.mask,0,0);
    acc_event(c,c->acc);
}
APART void report_acc_off(Core *c) { report_acc(c); off_report(c); }
APART void report_supply_off(Core *c) { ev(c,0xD1,c->in.supply); ev0(c,0x22); }
/* Stock flushes the mask and ACC state before the panel notice. */
void shutdown_panel(Core *c) {
    if(++c->ind.report_timer==10) {
        c->ind.report_timer=0;
        if(c->acc) stock_indicator(c);
    }
    if(c->acc) report_acc(c);
    else {
        report_supply_off(c);
        ev0(c,0x32);
    }
    panel_refresh(c);
    off_report(c);
}
void shutdown_notice(Core *c) {
    off_report(c);
    ev0(c,0);
    off_report(c);
}
/* Standby or the DVD source (0, also the one after a start) pauses with the panel. Both outlast a sleep and a restart of the host. */
CLANG_INLINE static bool idling(const Core *c) { return !c->source && !c->standby; }
static void idle_reply(Core *c) { event(c,1,0x10,0); }
uint16_t play_pause(Core *c) {
    if(c->paused) return 0;
    c->paused=true;
    if(c->standby) ev0(c,0x11);
    if(!idling(c)) return 0;
    c->radio_at=c->now|1u;
    return T_IDLE_HOLD;
}
/* Callers in state_command already enforce c->ready. */
STOCK_CLANG_INLINE(static) void line_command(Core *c, uint8_t bit, uint8_t reply, bool on) {
    put_bit(c,&c->set.lines,bit,on);
    if(bit!=LINE_AMP || (!c->soft_at && !c->reboot)) ev(c,reply,on);
    if(bit==LINE_ANTENNA) antenna(c,on);
    if(bit==LINE_AMP) {
        /* The wish is stored either way. While power is going it must not start the amplifier. */
        bool blocked=on && (!audio_up(c) || !c->amp_session);
        /* A configured 6.5 s is a firm delay. Only the stock setting has the early 57 exception. */
        const AudioOptions *o=&c->set.audio;
        uint32_t free=o->amp_start_ds || (c->warm && o->amp_warm_ds) ? audio_amp_delay(c) : T_AMP_FREE;
        audio_note(c,blocked ? TRACE_AMP_BLOCKED : TRACE_AMP_REQUEST,on);
        if(blocked) core_sat_inc16(&c->audio.amp_blocked);
        if(!on || (!blocked && !(c->amp_due && age(c,c->amp_at)<free))) c->amp_want=on;
        c->amp_explicit_off=!on;
    }
}
static uint32_t beep_time(const Core *c) {
    return c->set.policy.beep_ms_10 ? (uint32_t)c->set.policy.beep_ms_10*10u : T_BEEP;
}
/* One tone, or several with pauses as long as a tone. The host is told once. */
static void beeps(Core *c, uint8_t count) {
    if(c->beep_off) return;
    ev(c,0x31,0);
    c->beep_until=c->now+beep_time(c); c->out.beep=true; c->beep_more=(uint8_t)(count-1);
}
static void beep(Core *c) { beeps(c,1); }
static void beep_long(Core *c) { beeps(c,c->set.audio.flags&AUDIO_BEEP_LONG ? 2 : 1); }
static void beep_switch(Core *c, bool on) {
    c->beep_off=!on;
    if(!on) { c->out.beep=false; c->beep_more=0; }
    put_bit(c,&c->set.lines,LINE_BEEP_OFF,!on);
    uint8_t *flags=&c->set.audio.flags;
    if(*flags&AUDIO_KEEP_BEEP) put_bit(c,flags,AUDIO_BEEP_IS_OFF,!on);
    ev(c,0x30,on);
}
static void beep_tick(Core *c) {
    if(c->out.beep && (int32_t)(c->now-c->beep_until)>=0) { c->out.beep=false; c->beep_next=c->now+beep_time(c); }
    if(c->power!=PWR_RUN) c->beep_more=0;
    if(c->beep_more && !c->out.beep && (int32_t)(c->now-c->beep_next)>=0) {
        --c->beep_more; c->beep_until=c->now+beep_time(c); c->out.beep=true;
    }
}

/* -- Keys ------------------------------------------------------------- */
#if PLATFORM_L6315
/* Share the split record addressing across matching, learning and import. */
APART uint8_t *wheel_slot(Settings *s, unsigned k) {
    return k<KEYS ? s->steering[k] : s->extra_steering[k-KEYS];
}
#endif
/* An erased six-channel slot is never a candidate. */
static uint8_t distance(const uint8_t *sample, const uint8_t *slot) {
    /* Skip empty slots before doing six ADC comparisons on every held tick. */
    unsigned at=0;
    while(at<CHANNELS && slot[at]==NONE) ++at;
    if(at==CHANNELS) return NONE;
    unsigned worst=0;
    for(unsigned i=0;i<CHANNELS;++i) {
        unsigned d=apart(sample[i],slot[i]);
        if(d>worst) worst=d;
    }
    return (uint8_t)worst;
}
CLANG_INLINE static bool idle(const Core *c, const uint8_t *sample) {
    for(unsigned i=0;i<CHANNELS;++i) if(sample[i]+4<c->baseline[i]) return false;
    return true;
}
/* Nearest learned key, provided no other key is almost as close. */
static uint8_t steering_match(Core *c, const uint8_t *sample) {
    uint8_t best=NONE, near=NONE, second=NONE;
    if(idle(c,sample)) return NONE;
#if PLATFORM_L6315
    /* Reuse only an exact, previously accepted sample. Keep running the
     * debounce and hold timers on every tick, including cache hits. */
    if(c->steer_filter.raw!=NONE && !distance(sample,c->wheel_sample))
        return c->steer_filter.raw;
    memcpy(c->wheel_sample,sample,CHANNELS);
#endif
    for(uint8_t k=0;k<WHEEL_KEYS;++k) {
        uint8_t d=distance(sample,wheel_slot(&c->set,k));
        if(d<near) { second=near; near=d; best=k; } else if(d<second) second=d;
    }
    uint8_t tol=c->set.policy.key_tol ? c->set.policy.key_tol : 25;
    return near<=tol && near+2u<second ? best : NONE;
}
static uint8_t level_of(const uint8_t *sample) {
    unsigned low=250;
    for(unsigned i=0;i<CHANNELS;++i) if(sample[i]<low) low=sample[i];
    return (uint8_t)(low/5);
}
static void key_level(Core *c, uint8_t k) {
    uint8_t level=level_of(wheel_slot(&c->set,k));
    if(PLATFORM_L6315) event(c,0x10,k<13 ? k+1 : k+0x54,level);
    else send2(c,0x36,k,level);
}
static void key_list(Core *c) {
    for(uint8_t k=0;k<WHEEL_KEYS;++k) key_level(c,k);
}
CLANG_INLINE static void steer_option(Core *c, bool on) {
    put_bit(c,&c->set.lines,LINE_STEER_OPT,on);
    event(c,0x10,0x50,on);
}
static void steering_store(Core *c, uint8_t key) {
    if(!c->learning || key>=WHEEL_KEYS || idle(c,c->in.steering)) return;
    if(line(c,LINE_STEER_OPT)) steer_option(c,false);      /* A wired key ends the option. */
    if(PLATFORM_L6315) for(uint8_t k=0;k<WHEEL_KEYS;++k) {
        uint8_t *old=wheel_slot(&c->set,k);
        if(k!=key && distance(c->in.steering,old)<=2) {
            put_fill(c,old,NONE,CHANNELS);
            key_level(c,k);
        }
    }
    put_all(c,wheel_slot(&c->set,key),c->in.steering,CHANNELS);
    key_level(c,key);
}
static void user_mute(Core *c, bool mute);
static void mute_toggle(Core *c);
void core_ir_complete(Core *c, uint32_t word) { ev(c,0x79,(word>>16)&1u); }
static uint32_t infrared_word(uint8_t request);
static void ir_enqueue(Core *c, uint32_t word) {
    if(!word) return;
    if((uint16_t)word!=0x8057 && !c->out.infrared && c->ir_head==c->ir_tail) { c->out.infrared=word; return; }
    uint8_t next=(uint8_t)((c->ir_head+1u)&3u);
    if(next!=c->ir_tail) { c->ir_q[c->ir_head]=word; c->ir_head=next; }
}
#if OPENFYT_TV_IR
static void tv_ir_key(Core *c, uint8_t code) {
    /* Low byte of the data pair in on-wire order, followed by its complement.
     * 8057 is EA01 bit-reversed for the numeric (MSB-first) encoder. */
    static const uint8_t keys[][2]={
        {1,0x52},{2,0x84},{3,0x44},{4,0x0f},{5,0x51},{6,0x0a},{7,0x1e},
        {8,0x0e},{9,0x1a},{10,0x53},{11,0x9e},{0x29,0x45},{0x39,0x17},
        {0x50,0x02},{0x52,0x92},{0x54,0x15},
        {0x32,0x0d},{0x33,0x16},{0x4d,0x18},{0x58,0x1c},{0x59,5},
        {0x5a,0x19},{0x5b,0x16},{0x5c,0x0d}
    };
    if(!c->tv_c89) return;
    for(unsigned i=0;i<sizeof keys/sizeof *keys;++i) if(code==keys[i][0]) {
        uint32_t value=keys[i][1];
        ir_enqueue(c,(i<16 ? 0x8057u : 0xea01u) | value<<16 | (255u-value)<<24);
        return;
    }
}
#endif
static void key_code(Core *c, uint8_t code);
static void state_command(Core *c, uint8_t code);
/* The first thirteen NOR L6315 slots have fixed press modes and actions.
 * NONE routes the code through the current source. Slots 14–24 are Android actions. */
typedef struct { uint8_t mode, group, op, arg; } WheelAction;
static const WheelAction wheel_actions[]={
    {0,0,0,0}, {0,0,0x10,0x20}, {2,0,0x21,9}, {1,0,0x21,7}, {1,0,0x21,8},
    {2,NONE,0,0x33}, {2,NONE,0,0x32}, {3,0,7,1}, {0,7,0x10,1}, {0,7,0x10,0},
    {0,NONE,0,0x38}, {2,NONE,0,0x31}, {2,NONE,0,0x30}
};
static void fixed_key(Core *c, uint8_t k, uint8_t trigger) {
    if(k>=13) { event(c,0x10,0x70,k-12); return; }
    const WheelAction *a=&wheel_actions[k];
    if(!k) {
        if(!c->reverse) { state_command(c,1); off_report(c); ev0(c,0); }
    } else if(a->group==NONE) {
        uint8_t code=a->arg;
        if(trigger==TRIGGER_LONG && c->source==1) code=(k&1) ? 0x42 : 0x41;
        if(c->source) key_code(c,code);
    } else if(trigger==TRIGGER_LONG && k==2) mute_toggle(c);
    else if(trigger==TRIGGER_LONG && k==7) ev(c,0x11,4);
    else event(c,a->group,a->op,a->arg);
}
static void dispatch_key(Core *c, uint8_t key, uint8_t trigger) {
    if(FEATURE_MACROS) for(unsigned i=0;i<MACROS;++i) {
        const Macro *m=&c->set.macros[i];
        if(!m->action || m->key!=key || m->trigger!=trigger) continue;
        switch(m->action) {
        case MACRO_MUTE: mute_toggle(c); break;
        case MACRO_FAN: if(!c->set.policy.fan_on_c) c->out.fan=m->arg ? PIN_HIGH : PIN_LOW; break;
        case MACRO_VCOM: break;                  /* Retired: it moved the panel's VCOM voltage. */
        case MACRO_INFRARED: ir_enqueue(c,infrared_word(m->arg)); break;
        case MACRO_REMAP: send2(c,0x34,m->arg,trigger); break;
        default: break;
        }
        return;
    }
    if(PLATFORM_L6315) fixed_key(c,key,trigger);
    else send2(c,0x34,key,trigger);
}
static void flush_click(Core *c) {
    if(c->click_pending) dispatch_key(c,c->last_key,TRIGGER_SHORT);
    c->click_pending=false;
    c->last_key=NONE;
}
static void key_event(Core *c, uint8_t key, bool is_long) {
    if(!is_long && c->set.policy.dblclick_ds) {
        if(c->last_key==key && age(c,c->last_key_at)<=(uint32_t)c->set.policy.dblclick_ds*100u) {
            c->last_key=NONE; c->click_pending=false;
            dispatch_key(c,key,TRIGGER_DOUBLE);
            return;
        }
        flush_click(c);
        c->last_key=key; c->last_key_at=c->now;
        if(c->set.policy.flags&POLICY_DBL_DELAY) { c->click_pending=true; return; }
    }
    dispatch_key(c,key,is_long ? TRIGGER_LONG : TRIGGER_SHORT);
}
static void key_released(Core *c) {
    if(c->press.key!=NONE && !c->press.sent) {
        beep(c); key_event(c,c->press.key,false);
    }
    c->press=(Press){.key=NONE};
}
STOCK_INLINE(APART static) void key_held(Core *c) {
    static const uint16_t limit[7]={0,0,2000,5000,10000,20000,6000};
    Press *p=&c->press;
    if(p->key==NONE) return;
    uint8_t mode=PLATFORM_L6315 ? (p->key<13 ? wheel_actions[p->key].mode : 0) : c->set.mode[p->key];
    if(p->held<UINT16_MAX) ++p->held;
    if(p->sent) {
        if(mode!=1 || p->held<(p->repeats ? 100 : 500)) return;
        p->held=0;
        if(!(p->repeats&1)) beep(c);
        p->repeats=p->repeats==2 ? 1 : p->repeats+1;
    } else if(mode<2) {
        if(p->held<T_PRESS) return;
        p->sent=true; p->held=0; beep(c); key_event(c,p->key,false);
        return;
    } else {
        if(mode>=sizeof limit/sizeof *limit || p->held<limit[mode]) return;
        p->sent=true; beep_long(c);
    }
    key_event(c,p->key,true);
}
/* True once when a value has been unchanged for the given time. */
static bool settle(Debounce *d, uint8_t raw, uint16_t time) {
    if(raw!=d->raw) { d->raw=raw; d->age=0; return false; }
    if(d->stable==raw) return false;
    if(++d->age<time) return false;
    d->stable=raw;
    return true;
}
static void steering(Core *c) {
    /* The idle level is the highest one seen for a sustained time. */
    bool higher=false;
    for(unsigned i=0;i<CHANNELS;++i) if(c->in.steering[i]>=c->baseline[i]+6) higher=true;
    if(!higher) c->base_count=0;
    else if(++c->base_count>=200) {
        c->base_count=0;
        for(unsigned i=0;i<CHANNELS;++i)
            if(c->in.steering[i]>c->baseline[i]) c->baseline[i]=c->in.steering[i];
    }
    if(c->learning) {
        if(age(c,c->learn_at)>=100) {
            c->learn_at=c->now;
            event(c,0x10,0,idle(c,c->in.steering) ? 50 : 0);
            for(uint8_t i=0;i<CHANNELS;++i) event(c,0x10,0x51+i,c->in.steering[i]);
        }
        key_released(c); c->steer_filter=(Debounce){NONE,NONE,0};
        return;
    }
    if(settle(&c->steer_filter,steering_match(c,c->in.steering),T_STEER)) {
        key_released(c);
        c->press.key=c->steer_filter.stable;
    }
    key_held(c);
}
static uint8_t panel_find(const Core *c, unsigned row, uint8_t level) {
    uint8_t best=NONE, near=5;
    for(uint8_t i=0;i<PANEL_KEYS;++i) if(c->set.panel[row][i][1]!=NONE) {
        uint8_t d=apart(level,c->set.panel[row][i][0]);
        if(d<near) { near=d; best=i; }
    }
    return best;
}
static void panel_list(Core *c) {
    uint8_t list[PANEL_ROWS*PANEL_KEYS]; unsigned n=0;
    for(unsigned r=0;r<PANEL_ROWS;++r) for(unsigned i=0;i<PANEL_KEYS;++i)
        if(c->set.panel[r][i][1]!=NONE) list[n++]=c->set.panel[r][i][1];
    if(!n) list[n++]=NONE;
    send(c,0xC3,list,n);
}
static void panel_learn(Core *c, unsigned row, uint8_t level) {
    if(c->panel_pending==NONE) return;
    for(unsigned r=0;r<PANEL_ROWS;++r) for(unsigned i=0;i<PANEL_KEYS;++i)
        if(c->set.panel[r][i][1]==c->panel_pending) { put(c,&c->set.panel[r][i][0],NONE); put(c,&c->set.panel[r][i][1],NONE); }
    uint8_t slot=panel_find(c,row,level);
    for(uint8_t i=0;i<PANEL_KEYS && slot==NONE;++i) if(c->set.panel[row][i][1]==NONE) slot=i;
    if(slot==NONE) return;
    put(c,&c->set.panel[row][slot][0],level);
    put(c,&c->set.panel[row][slot][1],c->panel_pending);
    c->panel_pending=NONE;
    panel_list(c);
}
STOCK_CLANG_INLINE(APART static) void panel_keys(Core *c) {
    for(unsigned r=0;r<PANEL_ROWS;++r) {
        Debounce *d=&c->panel_filter[r];
        uint8_t level=c->in.panel[r];
        /* Converter noise of a few counts is the same press. */
        if(apart(level,d->raw)<=3) level=d->raw;
        if(!settle(d,level,T_PANEL_KEY)) continue;
        if(c->panel_down!=NONE) { send2(c,0xC4,c->panel_down,0); c->panel_down=NONE; }
        if(level>=0xF0) continue;
        if(FEATURE_PANEL_LEARNING && c->panel_learning) { panel_learn(c,r,level); continue; }
        uint8_t slot=panel_find(c,r,level);
        if(slot==NONE) continue;
        c->panel_down=c->set.panel[r][slot][1];
        send2(c,0xC4,NONE,0); send2(c,0xC4,c->panel_down,1);
    }
}
static void knob(Core *c) {
    uint8_t v=c->in.knob, was=c->knob, at=0;
    if(v>=0x51 && v<0x60) at=1; else if(v>=0x6B && v<0x7A) at=2;
    else if(v>=0x92 && v<0xA1) at=4; else if(v>=0xF8) at=3;
    if(!at || at==was) return;
    c->knob=at;
    if(was && (at==2 || at==4) && was!=2 && was!=4)
        ev(c,0x21,(at==2)==(was==1) ? 7 : 8);
}

/* NEC address and command bytes by request number, as observed on the output pin.
 * Requests 16 to 23 do not follow the NEC complement rule. Receivers may depend on it. */
static uint32_t infrared_word(uint8_t request) {
    static const uint8_t first[]={0x02,0x08,0x06,0x05,0x0D,0x0E,0x00,0x1E,0x1D,0x09,0x0A};
    static const uint8_t second[]={0x03,0x02,0x05,0x06,0x07,0x08,0x07,0x13};
    if(request<sizeof first) {
        uint8_t code=first[request];
        return 0xBF00u|(uint32_t)code<<16|(uint32_t)(uint8_t)~code<<24;
    }
    if(request==22) return 0xF807FD02u;
    if(request>=16 && request<16+sizeof second) return 0xFB00FF00u|(uint32_t)second[request-16]<<16;
    return 0;
}

/* -- Host commands ---------------------------------------------------- */
APART static void first_report(Core *c) { event(c,1,0x21,1); ev(c,5,0xF2); }
static void send_bits(Core *c) {
    for(uint8_t i=0;i<16;++i) send2(c,0x0C,i,c->set.bits[i/8]>>i%8&1);
}
static void repeat_release(Core *c);
/* A real host or wired transition starts the burst. State queries and
 * CAN-only camera changes must not restart it. */
static void camera_edge(Core *c) {
    bool active=c->reverse || c->cam_host;
    if(!active) { c->reverse_left=10; return; }
    c->reverse_left=0; ev(c,0x23,3);
}
APART static void announce(Core *c) {
    const Settings *s=&c->set;
    uint8_t modes[2*KEYS];
    /* The host takes the panel over, dark until it asks for it. */
    if(!c->ready) {
        c->panel_host=panel_fixed(c) || panel_request(c);
        if(c->panel_on) panel_refresh(c);
    }
    bool again=c->ready;
    power_set_ready(c); c->gate=true; c->paused=false;
    if(c->clock_due) { c->clock_due=false; send(c,0x0D,c->rtc,6); }
    ev0(c,1); first_report(c);
    if(!again) ev0(c,1);
    if(!c->greeted) { c->greeted=true; ev(c,0x11,0xDD); }
    ev(c,0x96,c->panel_keep);
    send3(c,0x0A,s->mask,0,0);
    send_bits(c);
    send_text(c,0xE0,build_version);
    send(c,0xB5,s->tuple,4);
    send3(c,0x7E,2,s->threshold[0],s->threshold[1]);
    ev0(c,0x70);
    send(c,0x61,s->protocol,2);
    ev(c,0x7A,s->can_opt);
    { uint8_t b0=(uint8_t)(c->bus_baud>>16), b1=(uint8_t)(c->bus_baud>>8), b2=(uint8_t)c->bus_baud;
      send(c,0x67,(const uint8_t[]){b0,b1,b2},3); }
    ev(c,0x15,0x0E);
    if(c->standby) ev0(c,0x10); else ev(c,4,c->source);
    ev0(c,1); ev0(c,c->host_silent ? 4 : 5);
    ev(c,0x22,(c->set.lines>>3)&1); ev(c,0x24,line(c,LINE_HANDBRAKE));
    ev(c,0x62,line(c,LINE_ANTENNA)); ev(c,5,0xF2);
    ev(c,0x30,!c->beep_off); ev(c,0x56,line(c,LINE_AMP));
    send_text(c,0xEF,"_ivd");
    send1(c,0xC0,1);
    send2(c,0x0B,4,s->vcom); send2(c,0x0B,6,s->avdd);
    if(PLATFORM_L6315) key_list(c);
    else {
        uint8_t *mo=modes;
        for(uint8_t i=0;i<KEYS;++i) if(s->mode[i]<7) { *mo++=i; *mo++=s->mode[i]; }
        send(c,0x33,modes,(unsigned)(mo-modes));
        for(uint8_t i=0;i<4;++i) send2(c,6,0x23+i,s->window[i]);
    }
    ev0(c,c->user_muted ? 2 : 3);
    /* ACC and reverse are independent reports, never part of the dump. */
    if(c->out.amp==PIN_HIGH) ev(c,0x12,0);
    if(idling(c) && !c->idle_at) {
        idle_reply(c);
        if(!again) { c->e4_idle=11; c->idle_at=(c->now+T_IDLE_FIRST)|1u; }
    }
    /* Asking again must not push back a sound that is already on its way. */
    if(c->silent && c->quiet_why==QUIET_POWER) c->quiet_why=QUIET_START;
    if(!again || !c->sound_due) sound(c,T_SOUND);
    antenna(c,true);
    /* Not while power is going: it would take back a stop that is under way. */
    if(audio_up(c) && !c->amp_session) {
        c->amp_session=c->amp_due=true;
        c->amp_at=c->now;
        /* Retained wake counts seven report boundaries from the first request. */
        c->amp_phase_ms=!PLATFORM_L6315 && c->wait==T_KEY_COLD ? (uint16_t)age(c,c->second_at) : 500;
        c->amp_fault=false;
    }
}
void ask_reboot(Core *c) {
    if(!power_running(c) || c->reboot) return;
    c->reboot=true; c->reboot_at=c->now; amp_off(c);
}
CLANG_INLINE_OR_APART static void alive(Core *c) { c->alive=true; c->cycles=0; }
/* Nothing on the panel to wait for: it is on, the host controls it, or the camera has it. */
bool settled(const Core *c) { return c->panel_on || c->ready || c->reverse; }
void lag(Core *c) { c->mute_at=c->now; c->lagging=true; }
/* The host is up. Without a configured lag the sound follows at once, as with the original. */
void unmute(Core *c) {
    if(!c->muted) return;
    c->muted=c->resuming=false;
    if(c->set.policy.unmute_lag_ds) lag(c);
    else c->lagging=false;
}
void drop_user_mute(Core *c) {
    c->mute_kept=false;
    if(!c->user_muted) return;
    c->user_muted=false; ev0(c,3);
}
/* The user's own wish. It does not end the wait for the host after a start or an ignition return. */
static void user_mute(Core *c, bool mute) {
    if(c->user_muted && !mute) lag(c);
    c->user_muted=mute; c->mute_kept=false;
}
static void mute_toggle(Core *c) {
    bool mute=!c->user_muted;
    user_mute(c,mute); ev0(c,mute ? 2 : 3);
}
STOCK_INLINE(APART static) void power_command(Core *c, uint8_t code) {
    switch(code) {
    case 0x56: case 0x60:
        alive(c); ev(c,0x89,code); c->temp_mute_until=0;
        if(code==0x56) {                         /* Unlike 60, also ends a mute by the user. */
            if(c->set.policy.unmute_lag_ds) user_mute(c,false);
            else c->user_muted=c->mute_kept=false;
        }
        if(c->resuming && !settled(c)) c->host_back=true; else unmute(c);
        break;
    case 0x5D: case 0x70: if(c->power==PWR_RUN) ask_reboot(c); break;
    case 0x5F: case 0x61: case 0x62: power_reply(c,code); break;
    case 0x71: {                                 /* Both mutes lift by themselves. */
        uint32_t t_temp=c->set.policy.temp_mute_ds ? (uint32_t)c->set.policy.temp_mute_ds*100u : T_TEMP_MUTE;
        c->temp_mute_until=(c->now+t_temp)|1u;
        quiet_for(c,QUIET_TEMP,t_temp+T_TEMP_SOUND);
        break;
    }
    case 0x80: ev(c,0x89,0x81); break;
    default: break;
    }
}
/* The silence of the idle source covers the change that ends it. */
static void idle_left(Core *c) { if(c->silent && c->sound_due && c->quiet_why==QUIET_SOURCE) sound(c,T_RADIO_NEXT); }
/* The host's sound source. Reported when it changes. Choosing one ends standby. */
/* In reverse the original leaves the source, standby and a soft off alone. */
/* A trailing {NONE,0} keeps the table valid when OPENFYT_SOURCE_MUTE_TABLE is empty;
 * 0xFF is the "no match" sentinel and falls through to the global duration. */
static uint8_t source_mute_tenths(uint8_t code) {
    static const uint8_t table[][2]={ OPENFYT_SOURCE_MUTE_TABLE {NONE,0} };
    for(unsigned i=0;i<sizeof table/sizeof *table;++i)
        if(table[i][0]!=NONE && table[i][0]==code) return table[i][1];
    return 0xFF;
}
static void source(Core *c, uint8_t code) {
    if(c->reverse || (c->source==code && !c->standby)) return;
    /* Ordinary source changes extend a pending mute without driving
     * an already released PA13 high. DVD entry owns its own hold. */
    if(code && c->silent) timer_arm(c,10);
    if(c->host_silent) { c->host_silent=false; sound(c,0); ev0(c,5); }
    bool returning=!code && (c->radio_at || c->dvd_paused);
    if(!code) {
        /* Re-entry cancels the pending DVD exit (9790). A cold entry clears
         * CC playback flags, while a quick return preserves them. */
        c->radio_at=0;
        if(!returning) c->dvd_playing=c->e4_cc=false;
        idle_reply(c); idle_reply(c);
    }
    if(code==0x15) {
        /* Stock AF74 skips the player reset when leaving mode 8 (source 7). */
        if(c->source!=7) {
            c->player_flags=0x82;
            c->player_time=c->player_track=0;
        }
        ev(c,0xFD,c->player_flags);
    }
    /* The original reports the radio a little after leaving the idle source. */
    if(!c->source && code) c->radio_at=c->now|1u;
    if(!code) { quiet_for(c,QUIET_SOURCE,T_RADIO_MUTE); } else idle_left(c);
    uint8_t tenths=source_mute_tenths(code);
    if(tenths==0xFF) tenths=c->set.audio.source_mute_10ms;
    if(tenths && code!=c->source) c->source_until=(c->now+tenths*10u)|1u;
    c->source=code; ev(c,4,code);
    /* While the host stays idle the original keeps saying so. */
    c->e4_idle=code ? 0 : 11;
    c->idle_at=code ? 0 : (c->now+(returning ? 1u : T_IDLE_FIRST))|1u;
    if(!code && c->dvd_paused) { c->dvd_paused=false; event(c,0xA1,2,0x60); }
    if(c->standby) { c->standby=false; ev0(c,0x11); }
}
/* Asks the host to return to what played before standby, which lasts until a source is chosen. */
static void standby_ended(Core *c) {
    uint8_t was=c->source;
    c->source=0x0E; ev0(c,0x11);
    if(was==0x0E || was==4) { c->standby=false; ev(c,4,0x0E); ev0(c,0x11); return; }
    ev(c,0x10,was==0x15 ? 0x0B : (uint8_t)((was&0xF0)*2+(was&0x0F)));
}
static bool host_parked(const Core *c) {
    return c->pm.bus_run && c->pm.last_wake_reason==WAKE_HOST_SERIAL;
}
STOCK_GCC_INLINE(APART static) void state_command(Core *c, uint8_t code) {
    /* Ungated in stock: answered while parked after PA10 wake and before 01 00 00. */
    switch(code) {
    case 0x52:                                   /* Too soon after the last one: ignored without an answer. */
        if(c->beep_from && age(c,c->beep_from)<T_BEEP_AGAIN) return;
        if(!c->beep_off) c->beep_from=c->now|1u;
        beep(c); return;
    case 0xA0: c->host_silent=false; timer_arm(c,0); ev0(c,5); return;
    case 0xA2:
        c->host_silent=true; c->mute_armed=false; silence(c,QUIET_HOST); ev0(c,4); return;
    case 0xA1: c->host_silent=true; ev0(c,4); return;
    case 0xF5: case 0xF6: ev(c,0xF5,code==0xF6); return;
    default: break;
    }
    /* Stock's 0x0800C814-table commands require power state 0 (settled ACC). */
    if(!power_table_held(c)) {
        static const uint8_t src_map[][2]={
            {0x10,0},{0x11,2},{0x12,1},{0x14,4},{0x15,5},{0x17,7},
            {0x19,9},{0x1A,0x15},{0x1E,7},{0x1F,9},
            {0x23,0x20},{0x24,0x21},{0x25,0x22},{0x26,0x23},
            {0x28,0x41},{0x29,0x42},{0x2A,0x43},{0x2B,0x44},{0x2C,0x45}
        };
        for(unsigned i=0;i<sizeof src_map/sizeof *src_map;++i) {
            if(src_map[i][0]==code) { source(c,src_map[i][1]); return; }
        }
        switch(code) {
        /* A settled power session (audio_up() is a subset of PWR_RUN) owns these two state requests. */
        case 0x00:
            if(c->power==PWR_RUN && !c->soft && !c->soft_at) {
                /* B91 throttles the state dump only. Even a repeated request
                 * ends the temporary PB6 mute. PA13 retains its deadline. */
                c->temp_mute_until=0;
                if(!c->gate || !c->b91) { c->b91=10; announce(c); }
            }
            return;
        case 0x01:
            if(c->power==PWR_RUN && !c->reverse) {
                drop_user_mute(c); c->muted=true; c->resuming=false;
                if(!c->soft && !c->soft_at) { c->soft_at=c->now|1; amp_off(c); }
            }
            return;
        case 0x02: case 0x03: case 0x04: ev(c,0x21,(uint8_t)(code+5)); return;
        case 0x05: case 0x06:
            if(c->reverse && !c->user_muted) {   /* Ignored, except to drop the mute that would return. */
                if(c->mute_kept) { c->mute_kept=false; ev0(c,3); }
                return;
            }
            if(code==0x05) { mute_toggle(c); return; }
            user_mute(c,false);
            /* Black-screen off is also a host display wake. */
            c->night_dark=false;
            if(c->resuming) c->host_back=true;
            else if(c->muted) { c->muted=false; lag(c); }
            ev0(c,3); return;
        case 0x18: case 0x1B: if(!c->standby) source(c,code==0x18 ? 8 : 0x0E); return;
    case 0x1C:                               /* Standby starts, or ends if it is on. */
            if(c->reverse) return;
            if(c->standby) standby_ended(c); else {
                idle_left(c);
                if(!c->source) c->radio_at=c->now|1u;
                c->standby=true; c->idle_at=0; c->e4_idle=0;
                ev0(c,0x10); ev0(c,0x10);
            }
            return;
        default: break;
        }
    }
    /* Stock's 0x08004862/0x08004A34 commands wait for the ready gate (C7E). */
    if(!c->gate) return;
    switch(code) {
    case 0x32: {
        bool on=!(c->set.lines&LINE_TOGGLE);
        put(c,&c->set.lines,(uint8_t)(c->set.lines^LINE_TOGGLE));
        ev(c,0x22,on); break;
    }
    case 0x42: case 0x43: line_command(c,LINE_HANDBRAKE,0x24,code&1); break;
    case 0x53: case 0x54: beep_switch(c,code==0x54); break;
    case 0x56: case 0x57: line_command(c,LINE_AMP,0x56,code&1); break;
    case 0x62: case 0x63: line_command(c,LINE_ANTENNA,0x62,code&1); break;
    case 0x76: case 0x77:                        /* Two fixed infrared codes, each confirmed. */
        c->touch_c2c=(code&1)!=0;
        if(FEATURE_FIXED_IR) ir_enqueue(c,0xFB02FF04u|((code&1u)<<16));
        break;
    case 0x96: case 0x97:
        c->panel_keep=code&1;
        put_bit(c,&c->set.lines,LINE_PANEL,code&1);
        ev(c,0x96,code&1); panel_refresh(c);
        break;
    case 0xA3: c->acc_pulse=10; break;
    case 0xC4: case 0xC5:
        c->cam_evt=(code&1) ? 3 : (c->cam_host || c->reverse) ? 2 : 0;
        c->cam_at=c->now+7u;
        break;
    case 0xC6: case 0xC7:
        c->panel_host=code&1;
        /* The host's panel-on command also wakes Night Panel. On its own the physical
         * Night Panel latch stays set, so repeated ON frames do not darken the screen
         * again until the next OFF -> ON cycle. */
        if(code&1) c->night_dark=false;
        ev(c,(uint8_t)(0x12+(code&1)),0); break;
    case 0xDB: case 0xDC: {
        uint8_t on=code==0xDC;
        put_bit(c,&c->set.bits[1],0x80,on);
        send2(c,0x0C,15,on); break;
    }
    default: break;
    }
}
static void steering_command(Core *c, uint8_t code) {
    if(code<=1) { c->learning=code; if(code) c->learn_at=c->now; event(c,0x10,0x80,code); }
    else if(code==2) {
        if(!PLATFORM_L6315) {
            c->learning=false;
            put_fill(c,c->set.steering,NONE,sizeof c->set.steering);
        }
        event(c,0x10,0x10,0); event(c,0x10,0x50,line(c,LINE_STEER_OPT)); key_list(c);
#if PLATFORM_L6315
    } else if(code==0x20) {
        put_fill(c,c->set.steering,NONE,sizeof c->set.steering);
        put_fill(c,c->set.extra_steering,NONE,sizeof c->set.extra_steering);
        key_list(c);
        if(line(c,LINE_STEER_OPT)) steer_option(c,false);
#endif
    } else if(code==0x50 || code==0x51) {
        steer_option(c,code&1); key_list(c);
    }
}
static void panel_command(Core *c, uint8_t code) {
    if(code==1) c->panel_learning=true;
    else if(code==2) {
        c->panel_learning=false; c->panel_pending=NONE;
        send2(c,0xC4,NONE,0);
        return;
    } else if(code==3) {
        if(!c->panel_learning) return;
        put_fill(c,c->set.panel,NONE,sizeof c->set.panel);
    } else if(code!=4) return;
    panel_list(c);
}
static void count(uint16_t *counter) { core_sat_inc16(counter); }
static unsigned host_queue(const Core *c);
static void bus_tap_emit(Core *c, uint8_t dir, uint8_t flags, const uint8_t *data, unsigned n) {
    if(!FEATURE_CAN || !FEATURE_CAN_TAP || !(c->bus_tap_mask&(dir ? 2u : 1u)) || !n || n>240) return;
    if(host_queue(c)+n+12+(c->native_tap ? 4u : 0u)>BUS_TX_LIMIT) return;  /* Never drop real 0xE9 traffic for tap mirroring. */
    uint8_t hdr[5]={1, dir, (uint8_t)(c->now>>8), (uint8_t)c->now, flags};
    bool saved=c->native_reply;
    c->native_reply=c->native_tap;
    send_prefixed(c,0xF5,hdr,sizeof hdr,data,n);
    c->native_reply=saved;
}
static void bus_send_raw(Core *c, const uint8_t *data, unsigned n, bool from_host) {
    /* If MCU immediate auto-ACK just sent 0xFF, suppress matching host single-byte 0xFFs. */
    if(FEATURE_CAN && from_host && n==1 && data[0]==0xFF) {
        if(c->bus_ack_due) c->bus_ack_due=false;
        if(c->bus_ack_dedup_cnt && (int32_t)(c->now-c->bus_ack_dedup_until)<0) {
            --c->bus_ack_dedup_cnt;
            if(!c->bus_ack_dedup_cnt) c->bus_ack_dedup_until=0;
            return;
        }
        c->bus_ack_dedup_cnt=0; c->bus_ack_dedup_until=0;
    }
    uint16_t head=c->bus_head;
    unsigned used=(uint16_t)(head-c->bus_tail);
    /* Asleep the port is off: a waiting byte would keep the controller from halting. */
    if(c->out.sleep || (unsigned)(BUS_SIZE-used)<n) { ++c->dropped; count(&c->bus_tx_dropped); return; }
    c->bus_tx_bytes+=n;
    if(from_host) ++c->bus_tx_frames;
    if(used+n>c->bus_tx_hwm) c->bus_tx_hwm=(uint16_t)(used+n);
    bus_tap_emit(c,1,from_host ? 0u : 2u,data,n);
    /* Write payload before publishing bus_head so USART2 TXE ISR never reads stale bytes. */
    for(unsigned i=0;i<n;++i) c->bus_tx[(uint16_t)(head+i)&(BUS_SIZE-1)]=data[i];
    compiler_barrier();
    c->bus_head=(uint16_t)(head+n);
}
static void bus_send(Core *c, const uint8_t *data, unsigned n) { bus_send_raw(c,data,n,true); }
static uint16_t sat16(uint32_t v) { return v>UINT16_MAX ? UINT16_MAX : (uint16_t)v; }
static void send_health(Core *c) {
    static const uint16_t first[]={
        FIELD(AS_16,health.boots), FIELD(AS_16,health.faults), FIELD(AS_16,health.stack_free) };
    static const uint16_t then[]={
        FIELD(AS_CAP16,dropped), FIELD(AS_CAP16,bad_frames),
        FIELD(AS_8,trial[0]), FIELD(AS_8,trial[1]), FIELD(AS_8,trial[2]), FIELD(AS_8,trial[3]) };
    uint8_t report[22], *to=report;
    *to++=1; *to++=c->health.reset_cause; *to++=c->health.storage; *to++=(uint8_t)c->power;
    to=PACK(c,to,first); to=put_be32(to,c->now/1000); to=PACK(c,to,then);
    send(c,0xF0,report,sizeof report);
}
static bool stale(const Core *c) {
    unsigned seconds=c->set.policy.fan_failsafe_s;
    return !c->temp_seen || age(c,c->temp_at)>=(seconds ? seconds : 60u)*1000u;
}
static void update_thermal_fan(Core *c) {
    const Policy *pol=&c->set.policy;
    if(stale(c)) { c->temp_seen=false; c->overtemp=false; }
    if(!pol->fan_on_c || c->power!=PWR_RUN) return;
    bool want=c->fan_auto;
    if(!c->temp_seen) want=true;
    else if(c->soc_temp>=pol->fan_on_c) want=true;
    else if(c->soc_temp<=pol->fan_off_c) want=false;
    if(want!=c->fan_auto) {
        c->fan_auto=want;
        log_event(c,want ? EVT_FAN_ON : EVT_FAN_OFF,c->soc_temp);
    }
    c->out.fan=c->fan_auto ? PIN_HIGH : PIN_LOW;
}
static void report_temperature(Core *c,uint8_t temp) {
    const Policy *pol=&c->set.policy;
    bool hot=pol->overtemp_c && temp>=pol->overtemp_c;
    if(hot && !c->overtemp) {
        log_event(c,EVT_OVERTEMP,temp);
        if(c->set.audio.flags&AUDIO_BEEP_WARN) beeps(c,3);
    }
    c->overtemp=hot;
    c->soc_temp=temp; c->temp_at=c->now; c->temp_seen=true;
    update_thermal_fan(c);
}
#if OPENFYT_DSP_GATE
APART static void dsp_route_changed(Core *c) {
    if(c->source!=c->dsp_source && c->dsp_state==2) {
        c->dsp_state=1; c->dsp_settle=c->now;
    }
}
__attribute__((always_inline)) static inline bool dsp_ready(const Core *c) {
    return c->acc && c->alive && c->ready && c->source!=SOURCE_NONE && !c->standby;
}
__attribute__((always_inline)) static inline bool dsp_policy_command(Core *c, const uint8_t *p, unsigned n) {
    if(n!=3 || p[0]!=0x7d || p[1]>2) return false;
    /* Volatile DSP readiness interlock. Never alter saved settings. */
    if(!p[1]) c->dsp_state=0;
    else if(p[1]==1) {
        dsp_route_changed(c);
        if(audio_up(c) && dsp_ready(c) && p[2]==c->source) {
            if(c->dsp_state!=2) {
                c->dsp_source=p[2]; c->dsp_state=2; c->dsp_settle=c->now;
            }
            c->dsp_seen=c->now;
        }
    }
    uint8_t flags=(c->out.unmute==PIN_LOW ? 1 : 0) | (c->out.amp==PIN_HIGH ? 2 : 0)
        | (c->dsp_state==2 ? 4 : 0) | (c->standby ? 8 : 0);
    uint8_t reply[]={0x7d,p[1],c->source,flags};
    send(c,0xF1,reply,sizeof reply);
    return true;
}
#endif
STOCK_INLINE(APART static) void policy_command(Core *c, const uint8_t *p, unsigned n) {
    if(n<1) return;
#if OPENFYT_DSP_GATE
    if(dsp_policy_command(c,p,n)) return;
#endif
    Policy *pol=&c->set.policy;
    if(p[0]==0) {
        send_block(c,0xF1,0,pol,sizeof *pol);
    } else if(p[0]==1 || p[0]==4) {
        Policy trial;
        bool single=p[0]==1;
        bool valid=single ? n==3 && p[1]<sizeof(Policy) : n==1+sizeof(Policy);
        if(valid) {
            const uint8_t *src=single ? (const uint8_t *)pol : p+1;
            memcpy(&trial,src,sizeof trial);
            if(single) ((uint8_t *)&trial)[p[1]]=p[2];
        }
        /* The two policies share a limit, so a change to either is checked against the other. */
        if(!valid || !policy_valid(&trial) || !power_policy_valid(&c->set.power_cfg,&trial)) {
            send3(c,0xF1,0xFF,p[0],single && n>1 ? p[1] : NONE);
            return;
        }
        bool grace=pol->acc_grace_s!=trial.acc_grace_s;
        if(pol->fan_on_c && !trial.fan_on_c && c->power==PWR_RUN) c->out.fan=PIN_HIGH;
        put_all(c,pol,&trial,sizeof trial);
        power_refresh(c);
        if(grace && c->acc) power_set_off_limit(c,power_eff_rap_ms(c),SHUT_ACC_TIMEOUT);
        if(single) send(c,0xF1,p,3);
        else send2(c,0xF1,4,0);
    } else if(p[0]==5 && n==2 && p[1]<2) {
        /* Unlike 01 00 05, repeating it changes nothing. */
        /* Explicit off also cancels a mute parked temporarily for reversing tones. */
        if(c->user_muted!=(bool)p[1]) mute_toggle(c);
        else if(!p[1]) c->mute_kept=false;
        send(c,0xF1,p,2);
    } else if(p[0]==6 && n==4) {
        /* Host-reported vehicle state bridge: flags, speed_kmh, illum_pct. */
        bool prev_door=c->veh_host_flags&VEH_DOOR_DRIVER;
        c->veh_host_flags=p[1]; c->veh_speed_kmh=p[2]; c->veh_illum_pct=p[3];
        c->veh_host_at=c->now; c->veh_host_valid=true;
        if(!prev_door && (p[1]&VEH_DOOR_DRIVER)) power_on_door(c);
        send(c,0xF1,p,4);
    } else if(p[0]==2 && n==2 && p[1]<=150) {
        report_temperature(c,p[1]);
        send3(c,0xF1,2,c->soc_temp,(uint8_t)(c->out.fan==PIN_HIGH));
    } else if(p[0]==3 && n>=5 && p[4]<=100) {
        put_all(c,pol->rgb,p+1,sizeof pol->rgb); put(c,&pol->rgb_night_pct,p[4]);
        _Static_assert(offsetof(Policy,rgb_night_pct)==offsetof(Policy,rgb)+3,"sent as one block");
        send_block(c,0xF1,3,(const uint8_t *)pol+offsetof(Policy,rgb),4);
    } else send3(c,0xF1,0xFF,p[0],NONE);
}
static uint32_t hardware_baud(const Core *c) { return c->health.bus_hw_baud ? c->health.bus_hw_baud : c->out.baud; }
APART static void send_diag(Core *c) {
    uint8_t dig_in=(uint8_t)((c->acc ? 1 : 0)|(c->reverse ? 2 : 0)|(c->handbrake ? 4 : 0)
        |(c->out.mute==PIN_HIGH ? 8 : 0));       /* The second mute, for which dig_out has no room. */
    static const uint8_t pins[]={
        offsetof(Outputs,supply), offsetof(Outputs,host_power), offsetof(Outputs,panel), offsetof(Outputs,acc_out),
        offsetof(Outputs,fan), offsetof(Outputs,unmute), offsetof(Outputs,amp), offsetof(Outputs,antenna) };
    uint8_t dig_out=0;
    for(unsigned i=0;i<sizeof pins;++i)
        if(*(const Pin *)(const void *)((const uint8_t *)&c->out+pins[i])==PIN_HIGH) dig_out|=(uint8_t)(1u<<i);
    static const uint16_t inputs[]={
        FIELD(AS_8,in.supply), FIELD(AS_8,in.light), FIELD(AS_8,in.panel[0]), FIELD(AS_8,in.panel[1]), FIELD(AS_8,in.knob) };
    static const uint16_t counts[]={
        FIELD(AS_8,out.vcom), FIELD(AS_8,soc_temp),
        FIELD(AS_16,health.bus_errors), FIELD(AS_LOW16,bus_rx_bytes), FIELD(AS_LOW16,bus_tx_bytes),
        FIELD(AS_CAP8,health.bus_ore), FIELD(AS_CAP8,health.bus_fe), FIELD(AS_CAP8,health.bus_ne), FIELD(AS_CAP8,health.bus_ovf) };
    /* Appended later. Readers of the first 29 bytes are not affected. */
    static const uint16_t more[]={
        FIELD(AS_16,health.bus_ore), FIELD(AS_16,health.bus_fe), FIELD(AS_16,health.bus_ne), FIELD(AS_16,health.bus_ovf),
        FIELD(AS_32,bus_rx_bytes), FIELD(AS_32,bus_tx_bytes), FIELD(AS_32,bus_sent),
        FIELD(AS_16,bus_rx_dropped), FIELD(AS_16,bus_tx_dropped), FIELD(AS_16,bus_bad),
        FIELD(AS_8,health.bus_tx_on), FIELD(AS_8,set.avdd), FIELD(AS_8,mute_reason) };
    uint8_t d[58+AUDIO_DIAG-1], *to=d;
    *to++=1; to=PACK(c,to,inputs);
    memcpy(to,c->in.steering,CHANNELS); to+=CHANNELS;
    *to++=dig_in; *to++=dig_out; to=PACK(c,to,counts);
    to=put_be16(to,hardware_baud(c)/100u);
    to=PACK(c,to,more);
    audio_diag(c,to);                            /* Bytes 58..69 of the frame. */
    send(c,0xF2,d,sizeof d);
}
APART static void send_blackbox(Core *c, bool wide) {
    uint8_t buf[12+EVENTS_MAX*6], *to=buf;
    const Health *h=&c->health;
    *to++=wide ? 2 : 1;
    to=put_be32(to,h->fault_pc);
    to=put_be32(to,h->fault_lr);
    to=put_be16(to,h->bus_errors);
    *to++=c->event_count;
    unsigned idx=c->event_head>=c->event_count ? c->event_head-c->event_count : c->event_head+EVENTS_MAX-c->event_count;
    for(unsigned i=0;i<c->event_count;++i) {
        const EventLog *e=&c->events[idx];
        if(++idx==EVENTS_MAX) idx=0;
        uint32_t t=e->up_s;
        if(wide) to=put_be32(to,t);
        else to=put_be16(to,t>UINT16_MAX ? UINT16_MAX : t);
        *to++=e->code; *to++=e->arg;
    }
    send(c,0xF3,buf,(unsigned)(to-buf));
}
void core_host_reset(Core *c) { c->rx_length=0; ++c->bad_frames; }
void core_saved(Core *c, bool ok) {
    c->save_outstanding=false; c->saved=ok; c->saved_at=c->now;
    /* Flash erase/program stalls the CPU for 20-40 ms; do not treat in-flight CAN bytes as truncated. */
    c->bus_last=c->now; c->bus_at=c->now;
    if(ok) { c->save_failures=0; core_sat_inc16(&c->saves); }
    else {
        if(c->save_failures<255) ++c->save_failures;
        c->dirty=true;
    }
}
void core_confirmed(Core *c, bool ok) { send2(c,0xF4,4,ok ? 0 : 1); }
/* Stream F4 09 directly into the TX ring without a 249 B stack buffer (AIP-029). */
static void send_audio_trace(Core *c) {
    const AudioLog *a=&c->audio;
    unsigned count=a->traced<TRACE_MAX ? a->traced : TRACE_MAX;
    int sum=begin_frame(c,0xF4,9u+count*6u);
    if(sum<0) return;
    uint8_t check=(uint8_t)sum;
    uint8_t hdr[9];
    hdr[0]=9; hdr[1]=1;
    uint8_t *to=core_be32(hdr+2,c->now);
    to=core_be16(to,a->traced);
    *to=(uint8_t)count;
    check=append_bytes(c,check,hdr,sizeof hdr);
    unsigned slot=a->wpos>=count ? a->wpos-count : a->wpos+TRACE_MAX-count;
    for(unsigned i=0;i<count;++i) {
        uint8_t ent[6];
        uint8_t *e=core_be32(ent,a->trace_at[slot]);
        *e++=a->trace_sig[slot]; *e=a->trace_val[slot];
        check=append_bytes(c,check,ent,sizeof ent);
        if(++slot==TRACE_MAX) slot=0;
    }
    tx_put(c,check);
}
APART static void maint_command(Core *c, const uint8_t *p, unsigned n) {
    if(!n) return;
    if(n!=1 && p[0]!=2 && p[0]!=4 && p[0]!=7 && p[0]!=10 && p[0]!=12) return;
    if(p[0]==1) {
        uint8_t prev_fan=c->set.policy.fan_on_c;
        Policy stock;
        policy_default(&stock);
        put_all(c,&c->set.policy,&stock,sizeof stock); power_refresh(c);
        if(c->acc) power_set_off_limit(c,power_eff_rap_ms(c),SHUT_ACC_TIMEOUT);
        if(prev_fan && c->power==PWR_RUN) c->out.fan=PIN_HIGH;
        send2(c,0xF4,1,0);
    } else if(p[0]==2) {
        unsigned len=0;
        while(len<127 && build_version[len]) ++len;
        send_prefixed(c,0xF4,(uint8_t[]){2, FEATURE_BITS>>24, FEATURE_BITS>>16&0xFF, FEATURE_BITS>>8&0xFF, FEATURE_BITS&0xFF},5,build_version,len);
    } else if(p[0]==3) {
        Health *h=&c->health;
        h->bus_errors=h->bus_ore=h->bus_fe=h->bus_ne=h->bus_ovf=h->bus_dma_hwm=0;
        c->bus_rx_bytes=c->bus_tx_bytes=c->bus_sent=0;
        c->bus_rx_frames=c->bus_valid_frames=c->bus_tx_frames=0;
        /* The 16-bit counts from bus_rx_dropped to bus_probe_fe0. A running probe compares with the last. */
        _Static_assert(offsetof(Core,rtc_ms)-offsetof(Core,bus_rx_dropped)==17*sizeof(uint16_t),"only bus counts in between");
        memset((uint8_t *)c+offsetof(Core,bus_rx_dropped),0,17*sizeof(uint16_t));
        c->bus_fe_logged=c->bus_drop_logged=c->bus_bad_logged=false;
        c->bus_probe_valid0=0;
        c->bus_baud_mismatch=false; c->bus_lost=false; c->bus_clear=true;
        send2(c,0xF4,3,0);
    } else if(p[0]==4 && n==5 && !c->confirm_request) {
        uint32_t id=0;
        for(unsigned i=1;i<=4;++i) id=(id<<8)|p[i];
        if(c->confirm_armed && age(c,c->confirm_arm_at)<=5000u) {
            c->confirm_armed=false;
            if(c->confirm_id==id) c->confirm_request=true;
            else send2(c,0xF4,4,1);
        } else {
            c->confirm_armed=true; c->confirm_id=id; c->confirm_arm_at=c->now;
            send2(c,0xF4,4,2);
        }
    } else if(p[0]==5) {
        static const uint16_t fault[]={
            FIELD(AS_32,health.image_id), FIELD(AS_8,health.reset_flags), FIELD(AS_8,health.fault_ipsr), FIELD(AS_32,health.fault_sp),
            FIELD(AS_16,health.uart_ore), FIELD(AS_16,health.uart_fe), FIELD(AS_16,health.uart_ovf) };
        static const uint16_t rest[]={ FIELD(AS_8,overtemp), FIELD(AS_8,save_failures), FIELD(AS_16,saves) };
        uint8_t status[22], *to=status;
        *to++=5; to=PACK(c,to,fault);
        *to++=!c->set.policy.fan_on_c ? 0 : stale(c) ? 2 : 1;
        to=PACK(c,to,rest);
        send(c,0xF4,status,(unsigned)(to-status));
    } else if(p[0]==8) {
        /* The stored settings as they are in memory, macros excluded (F4 06 has those). */
        send_block(c,0xF4,8,&c->set,offsetof(Settings,macros));
    } else if(FEATURE_MACROS && p[0]==6) {
        send_block(c,0xF4,6,c->set.macros,sizeof c->set.macros);
    } else if(FEATURE_MACROS && p[0]==7 && n==6 && p[1]<MACROS) {
        bool valid=macro_valid(p+2);
        if(valid) put_all(c,&c->set.macros[p[1]],p+2,sizeof(Macro));
        send3(c,0xF4,7,p[1],valid ? 0 : 1);
    } else if(FEATURE_AUDIO_LOG && FEATURE_AUDIO_TRACE && p[0]==9) {
        send_audio_trace(c);
    } else if(FEATURE_AUDIO_LOG && p[0]==10 && (n==1 || (n==2 && p[1]==1))) {
        uint8_t data[AUDIO_STATS];
        if(n==2) audio_clear(c);
        audio_stats(c,data);
        send(c,0xF4,data,sizeof data);
    } else if(p[0]==11) {
        send_block(c,0xF4,11,&c->set.audio,sizeof c->set.audio);
    } else if(p[0]==12) {
        AudioOptions wanted;
        bool valid=n==1+sizeof wanted;
        if(valid) memcpy(&wanted,p+1,sizeof wanted);
        valid=valid && audio_options_valid(&wanted);
        if(valid) {
            /* Whether beeps are off is a state of its own, which only the option to keep it stores. */
            wanted.flags=(uint8_t)(wanted.flags&~AUDIO_BEEP_IS_OFF);
            if((wanted.flags&AUDIO_KEEP_BEEP) && c->beep_off) wanted.flags|=AUDIO_BEEP_IS_OFF;
            put_all(c,&c->set.audio,&wanted,sizeof wanted);
        }
        send2(c,0xF4,12,valid ? 0 : 1);
    }
}
static bool veh_moving(const Core *c) {
    return (c->veh_host_flags&VEH_MOVING) || c->veh_speed_kmh;
}
APART static void send_can_status(Core *c) {
    static const uint16_t setup[]={ FIELD(AS_8,set.protocol[0]), FIELD(AS_8,set.protocol[1]), FIELD(AS_8,set.can_opt) };
    static const uint16_t line[]={
        FIELD(AS_8,set.can_cfg.profile), FIELD(AS_8,bus_det_profile), FIELD(AS_8,set.can_cfg.uart_mode),
        FIELD(AS_8,set.can_cfg.auto_ack_ms), FIELD(AS_8,set.can_cfg.flags) };
    static const uint16_t counts[]={
        FIELD(AS_32,bus_rx_frames), FIELD(AS_32,bus_tx_frames), FIELD(AS_16,bus_auto_acks), FIELD(AS_16,bus_rx_dropped_bytes),
        FIELD(AS_16,bus_tx_swd_dropped), FIELD(AS_16,bus_dedup_dropped), FIELD(AS_16,bus_filtered_dropped),
        FIELD(AS_16,health.bus_dma_hwm), FIELD(AS_16,bus_tx_hwm) };
    uint8_t st=(uint8_t)((c->bus_baud_mismatch ? 1 : 0)|(c->bus_lost ? 2 : 0)|(c->bus_tap_mask ? 4 : 0)
        |(c->veh_host_valid ? 8 : 0)|(veh_moving(c) ? 16 : 0)|(c->can_reverse || (c->veh_host_flags&VEH_REVERSE) ? 32 : 0)
        |(c->can_night || (c->veh_host_flags&VEH_NIGHT) ? 64 : 0)
        |(c->can_door_driver || (c->veh_host_flags&VEH_DOOR_DRIVER) ? 128 : 0));
    uint16_t rx_age=c->bus_ever_rx ? sat16(age(c,c->bus_last)) : UINT16_MAX;
    uint16_t val_age=c->bus_rx_frames ? sat16(age(c,c->bus_last_valid)) : UINT16_MAX;
    uint8_t d[55], *to=d;
    *to++=0; to=PACK(c,to,setup);
    to=put_be32(to,hardware_baud(c)); to=put_be32(to,baud_of(c->set.baud));
    *to++=c->baud_hold; to=PACK(c,to,line); *to++=st;
    to=PACK(c,to,counts); to=put_be16(to,rx_age); to=put_be16(to,val_age);
    *to++=c->bus_last_len;
    memcpy(to,c->bus_last_frame,8); to+=8;
    *to++=0;                                     /* Reserved. Readers expect 56 bytes. */
    send(c,0xF5,d,(unsigned)(to-d));
}
static const uint8_t bus_lb_pat[4]={0xAA, 0x55, 0xF5, 0x09};
static const uint8_t bus_ack_byte=0xFF;
static const uint8_t bus_init_2e[]={0x2E, 0x81, 0x01, 0x01, 0x7C};

static void bus_probe_start(Core *c);
static void bus_probe_stop(Core *c, uint8_t state);
STOCK_GCC_INLINE(APART static) void can_command(Core *c, const uint8_t *p, unsigned n) {
    static const uint8_t need[10]={1, 2, 3, 2, 9, 6, 10, 1, 2, 1};
    if(n<1) return;
    uint8_t sub=p[0];
    if(sub>=sizeof need || (sub==2 ? n<3 : n!=need[sub])) goto bad;
    switch(sub) {
    case 0: send_can_status(c); return;
    case 1:
        if(!FEATURE_CAN_TAP || p[1]>3) goto bad;
        c->native_tap=c->native_reply && p[1];
        c->bus_tap_mask=p[1]; send2(c,0xF5,1,p[1]); return;
    case 2:
        if(!FEATURE_CAN_INJECT || p[1]>1) goto bad;
        if(veh_moving(c)) { send3(c,0xF5,2,p[1],1); return; }
        if(p[1]==0) { for(unsigned i=2;i<n;++i) core_bus(c,p[i]); }
        else bus_send_raw(c,p+2,n-2,true);
        send3(c,0xF5,2,p[1],0); return;
    case 3: {
        static const uint8_t off[3]={0, offsetof(CanConfig,rules), offsetof(CanConfig,filters)};
        static const uint8_t len[3]={8, sizeof c->set.can_cfg.rules, sizeof c->set.can_cfg.filters};
        if(p[1]>2 || (p[1]==1 && !FEATURE_CAN_RULES) || (p[1]==2 && !FEATURE_CAN_FILTERS)) goto bad;
        send_prefixed(c,0xF5,p,2,(const uint8_t *)&c->set.can_cfg+off[p[1]],len[p[1]]);
        return;
    }
    case 4: {
        bool ok=can_head_valid(p+1);
        if(ok) put_all(c,&c->set.can_cfg,p+1,8);
        send2(c,0xF5,4,ok ? 0 : 1); return;
    }
    case 5: {
        if(!FEATURE_CAN_FILTERS || p[1]>=CAN_FILTERS) goto bad;
        bool ok=p[3]<=CAN_FILT_DROP;
        if(ok) {
            put_all(c,&c->set.can_cfg.filters[p[1]],p+2,sizeof(CanFilter));
            c->dedup_len[p[1]]=0;
            bus_update_flags(c);
        }
        send3(c,0xF5,5,p[1],ok ? 0 : 1); return;
    }
    case 6: {
        if(!FEATURE_CAN_RULES || p[1]>=CAN_RULES) goto bad;
        bool ok=can_rule_valid(p+2);
        if(ok) { put_all(c,&c->set.can_cfg.rules[p[1]],p+2,sizeof(CanRule)); bus_update_flags(c); }
        send3(c,0xF5,6,p[1],ok ? 0 : 1); return;
    }
    case 7:
        put_fill(c,&c->set.can_cfg,0,sizeof c->set.can_cfg);
        can_signals_clear(c); bus_update_flags(c);
        send2(c,0xF5,7,0); return;
    case 8: {
        if(!FEATURE_CAN_AUTOBAUD || p[1]>1) goto bad;
        if(p[1]==1) bus_probe_start(c);
        else if(c->bus_probe_state==1) bus_probe_stop(c,0);
        uint32_t b=c->bus_probe_baud ? c->bus_probe_baud : baud_of(c->set.baud);
        uint8_t out[7];
        out[0]=8; out[1]=c->bus_probe_state;
        put_be32(out+2,b); out[6]=c->bus_det_profile;
        send(c,0xF5,out,sizeof out); return;
    }
    case 9:
        if(!FEATURE_CAN_LOOPBACK) goto bad;
        c->bus_lb_active=true; c->bus_lb_pos=0; c->bus_lb_at=c->now;
        bus_send_raw(c,bus_lb_pat,sizeof bus_lb_pat,false); return;
    }
bad:
    send2(c,0xF5,0xFF,sub);
}
static void enqueue_baud(Core *c, uint32_t target) {
    if(!c->baud_hold) {
        if(target==c->out.baud) return;
        c->baud_q_tail=0;
        c->baud_mark[0]=c->bus_head;
        c->baud_next[0]=target;
        c->baud_q_head=1;
        compiler_barrier();
        c->baud_hold=true;
        return;
    }
    uint8_t head=c->baud_q_head;
    uint32_t last=c->baud_next[(head+BAUD_QUEUE-1)%BAUD_QUEUE];
    if(target==last) return;
    uint8_t next=(uint8_t)((head+1)%BAUD_QUEUE);
    if(next==c->baud_q_tail) {
        c->baud_next[(head+BAUD_QUEUE-1)%BAUD_QUEUE]=target;
    } else {
        c->baud_mark[head]=c->bus_head;
        c->baud_next[head]=target;
        compiler_barrier();
        c->baud_q_head=next;
    }
}
void core_prompt(Core *c) { ev0(c,0x21); }
/* p holds n argument bytes. Each case checks the arguments that it reads. */
static void power_mgr_cmd(Core *c, const uint8_t *p, unsigned n) {
    uint8_t reply[PWR_REPLY_MAX];
    bool dirty=false;
    unsigned rlen=power_command_f6(c,p,n,reply,veh_moving(c),&dirty);
    if(dirty) {
        if(c->acc) power_set_off_limit(c,power_eff_rap_ms(c),SHUT_ACC_TIMEOUT);
        changed(c);
    }
    if(rlen) send(c,0xF6,reply,rlen);
}
static bool stock_ready(const Core *c) {
    return c->power==PWR_RUN && c->ready && c->trial[0]==1 &&
        !c->set.protocol[0] && c->set.protocol[1]==61 && c->set.can_opt==158 &&
        hardware_baud(c) && !c->bus_baud_mismatch && !c->bus_lost &&
        c->gm_ack_mode==c->set.can_cfg.auto_ack_ms;
}
APART void indicator_up(Core *c, uint8_t most) { if(c->ind.report_timer<most) ++c->ind.report_timer; }
void stock_indicator(Core *c) {
    const Indicator *n=&c->ind;
    ev(c,0x17,n->act[2] ? 5 : n->act[1] ? 3 : n->act[0] ? 1 : 0);
}
APART static void indicator_group(Core *c) {
    c->ind.report_timer=0;
    if(c->acc || c->greeted) stock_indicator(c);
}
/* Allow the last rotation on the loss tick. Later ticks omit the
 * indicator and brake reports until the panel delay has elapsed. */
static bool panel_delay(const Core *c) {
    if(c->soft || !c->lost_at || c->lost_at==(c->now|1u)) return false;
    return age(c,c->lost_at)>=100u;
}
/* Stock blocks in a delay loop before it lights the panel of a host that has not
 * answered. It loses these scans, and sends one late report when it returns.
 * Traced on L7870 only. */
static bool host_report_hold(const Core *c) {
    if(PLATFORM_L6315 || c->power!=PWR_RUN) return false;
    if(c->lost_at && !c->soft) return panel_delay(c) && age(c,c->lost_at)<T_PANEL_OFF;
    if(c->ready) return false;
    if(c->wait==T_SUPPLY_CUT) return age(c,c->since)<c->panel_wait;
    if(c->panel_on || c->panel_keep) return false;
    return c->panel_low && age(c,c->ok_since)>=900u;
}
STOCK_GCC_APART(static) void indicators(Core *c, bool t10, bool t100, bool hold) {
    Indicator *n=&c->ind;
    if(hold) return;
    if(t10) {
        if(n->t_low[0]<254) ++n->t_low[0];
        if(n->t_low[1]<254) ++n->t_low[1];
    }
    bool flushed=n->report_timer>=10 && c->second_due;
    if(flushed) {
        indicator_group(c);
        if(c->lost_at) n->report_timer=1;
    }
    if(c->ind_recheck) {
        if(--c->ind_recheck) return;
        if((c->in.indicators&3u)==3u) { n->hz_age=0; n->act[2]=1; n->t_hi[0]=n->t_hi[1]=0; }
        goto report;
    }
    if(!t100) return;
    ++n->t_hi[0]; ++n->t_hi[1]; ++n->hz_age;
    {
        uint8_t v=c->in.indicators&3u;
        if(v==3u) { c->ind_recheck=30; return; }
        for(unsigned i=0;i<2;++i) {
            if(v&(1u<<i)) {
                n->t_hi[i]=0;
                if(n->t_low[i]>=40 && n->t_low[i]!=255) { n->act[i]=1; n->t_hi[i]=0; n->t_low[i]=255; }
            } else if(n->t_hi[i]>=11) { n->act[i]=0; n->t_low[i]=0; }
        }
    }
    if(n->hz_age>=7 && n->act[2]) n->act[2]=0;
report:
    {
        /* Stock sends assertions separately. A falling latch restarts the
         * periodic timer without publishing a premature clear. */
        for(unsigned i=0;i<3;++i) if(n->act[i]!=n->rep[i]) {
            n->report_timer=0;
            n->rep[i]=n->act[i];
            if(n->act[i]) ev(c,0x17,(uint8_t)(2*i+1));
        }
        bool closing_loss=c->lost_at && age(c,c->lost_at)<100u && c->second_due;
        if(c->soft_at || c->reboot || c->touch_delay ||
           (!c->soft && c->lost_at && (flushed || !closing_loss))) return;
        if(++n->report_timer==10) {
            indicator_group(c);
        }
    }
}
static void stop_stock(Core *c) {
    c->gm_telemetry=0;
    send3(c,0xF0,61,158,1);
    send_health(c);
    send_diag(c);
    send_can_status(c);
}
/* Stock 142-record 0x0800C814 table, compacted per group (group 04 is group 01 minus eight subs). */
static uint8_t key_lookup(uint8_t g, uint8_t s) {
    static const uint8_t g1[67]={0x38,0x38,0x39,0x30,0x31,0x32,0x33,0x57,0x56,0x52,0x50,0x40,0xff,0xff,0x5d,0x77,0xff,0xff,0xff,0xff,0xff,0xff,0xff,0xff,0xff,0xff,0xff,0xff,0xff,0xff,0x44,0xff,0xff,0xff,0xff,0x59,0x5b,0x5a,0x5c,0x58,0x54,0xff,0xff,0xff,0xff,0xff,0x01,0x02,0x03,0x04,0x05,0x06,0x07,0x08,0x09,0x0a,0x0b,0x29,0xff,0xff,0xff,0xff,0x2b,0x2a,0x2c,0x2d,0x2e};
    static const uint8_t g2[48] GAP_TABLES={0x23,0x41,0x42,0x39,0x36,0x11,0x12,0x32,0x33,0xb0,0xff,0xff,0xff,0xff,0x30,0x31,0xff,0xff,0xff,0xff,0xff,0xff,0xff,0xff,0xff,0xff,0xff,0xff,0xff,0xff,0xff,0xff,0xff,0xff,0xff,0x59,0x5b,0x5a,0x5c,0x58,0xff,0xff,0xff,0xff,0xff,0xff,0x54,0x56};
    static const uint8_t g3[23]={0xb1,0xb2,0x23,0x41,0x42,0x39,0x36,0x32,0x33,0x34,0x34,0x37,0x37,0xff,0x30,0x31,0xf6,0xff,0xff,0x70,0x71,0x72,0x7a};
    unsigned index=(unsigned)s-2;
    if(g==4 && (s==0x10 || s==0x11 || s==0x20 || s>=0x40)) return NONE;
    if(g==1 || g==4) return index<sizeof g1 ? g1[index] : NONE;
    if(g==2) return index<sizeof g2 ? g2[index] : NONE;
    if(g==3) return index<sizeof g3 ? g3[index] : NONE;
    return g==0x0a && s==0x40 ? 0x5f : NONE;
}
static const uint8_t dvd_keys[][2] GAP_TABLES={
    {0x23,0x21},{0x29,0x21},{0x30,0x22},{0x31,0x23},{0x32,0x5c},{0x33,0x5d},{0x34,0x1b},
    {0x37,0x1d},{0x38,0x28},{0x39,0x20},{0x40,0x12},{0x50,0x2f},{0x52,0x30},{0x56,0x2e},
    {0x57,0x2d},{0x58,0x32},{0x59,0x64},{0x5a,0x65},{0x5b,0x63},{0x5c,0x66}};
static void key_code(Core *c, uint8_t code) {
    if(c->reverse) return;
    if(code==0x77) { if(c->standby || c->source) source(c,0); return; }
    if(c->standby) return;
    if(code==0x5f) { ev(c,0x11,0x2b); return; }
    if(FEATURE_DVD_KEYS && code==0x44) { event(c,0xa1,2,0x5b); return; }
    uint8_t src=c->source;
    if(src==0) {
        if(!FEATURE_DVD_KEYS) return;
        if(code==0x54) { event(c,1,0x20,0x25); event(c,0xa1,2,0x2c); }
        else if((unsigned)(code-1)<11) event(c,0xa1,2,code-1);
        else if((unsigned)(code-0x2c)<3) event(c,0xa1,0x60,code-0x2b);
        else if(FEATURE_DVD_KEYS) for(unsigned i=0;i<sizeof dvd_keys/sizeof *dvd_keys;++i)
            if(dvd_keys[i][0]==code) { event(c,0xa1,2,dvd_keys[i][1]); break; }
    } else if(src==1) {
        static const uint8_t keys[]={2,3,4,5,6,7,0x23,0x30,0x31,0x32,0x33,0x34,0x36,0x37,
            0x38,0x41,0x42,0x70,0x71,0x72,0x7a,0xb1,0xb2,0xf6};
        for(unsigned i=0;i<sizeof keys;++i)
            if(keys[i]==code) { event(c,3,0x82,code==0x38 ? 0x23 : code); break; }
    } else if(src==2) {
#if OPENFYT_TV_IR
        tv_ir_key(c,code);
#endif
    } else if(src==9 && code==0x38) {
        event(c,7,0x20,c->bt_toggle); c->bt_toggle^=1;
    } else {
        /* Source, first key, last key, event group, subcommand, first value. */
        static const uint8_t ranges[][6]={
            {7,1,10,7,0x30,0}, {9,0x32,0x33,7,0x20,3},
            {0x15,1,10,0x38,0x40,0}, {0x15,11,11,0x38,0x40,13},
            {0x15,0x30,0x31,1,0x20,5}, {0x15,0x32,0x33,0x38,0x30,0},
            {0x15,0x38,0x38,0x38,0x20,0}
        };
        for(unsigned i=0;i<sizeof ranges/sizeof *ranges;++i) {
            const uint8_t *r=ranges[i];
            if(src==r[0] && code>=r[1] && code<=r[2]) {
                event(c,r[3],r[4],r[5]+code-r[1]);
                break;
            }
        }
    }
}
static void stock_reset_b(Core *c) {
    Settings *s=&c->set;
    reset_fields(s);
    c->panel_keep=false;
    changed(c);
}
/* Only changes to elapsed time and track number clear the FD acknowledgement.
 * Comparing the original seconds is equivalent to comparing stock's h:m:s. */
static void stock_74(Core *c, const uint8_t *p, unsigned n) {
    uint8_t flags=c->player_flags, arg=p[1];
    if(p[0]==1 || p[0]==3) {
        if(n<3) return;
        uint16_t *old=p[0]==1 ? &c->player_time : &c->player_track;
        uint16_t value=(uint16_t)((arg<<8)|p[2]);
        if(*old!=value) { *old=value; flags&=0x7F; }
    } else if(p[0]==5 && (arg==1 || arg==2)) {
        flags=(uint8_t)((flags&0xF3)|(arg<<2));
        if((flags^c->player_flags)&4) timer_arm(c,flags&4 ? 10 : 0);
    } else if(p[0]==6 && n>=3) {
        if(arg>=1 && arg<=3) flags=(uint8_t)((flags&0x9F)|((arg-1)<<5));
        flags=(uint8_t)((flags&0xEF)|(p[2]==1 ? 0x10 : 0));
    }
    c->player_flags=flags;
}
static void stock_e4(Core *c, const uint8_t *p) {
    if(p[0]!=0xCC) return;
    c->dvd_playing=(p[1]>=2 && p[1]<=7) || p[1]==0x0D;
    bool now=c->dvd_playing && p[1]!=5 && p[1]!=7;
    if(c->source==0 && c->e4_cc!=now) timer_arm(c,now ? 10 : 0);
    c->e4_cc=now;
}
APART static void cmd_01(Core *c, const uint8_t *p, unsigned n) {
    /* The two ordered handshakes share a parser. Interleaving another
     * group cancels progress. The long hold never masks a low supply. */
    uint8_t prev=c->handshake;
    c->handshake=0;
    /* Stock clears B8B on cancellation but retains the count at B98. */
    if(c->host_hold_s) { c->paused_hold_s=c->host_hold_s; c->host_hold_s=0; }
    if(p[0]==0x7D && n==2 && p[1]<=150) report_temperature(c,p[1]);
    else if(FEATURE_GM_TELEMETRY && p[0]==0xAA && p[1]==0x55 && c->gm_telemetry) {
        if(c->gm_telemetry>=9) {
            if(!stock_ready(c)) { stop_stock(c); return; }
            c->gm_beat_at=c->now;
            if(c->gm_telemetry==9) stock_indicator(c);
            else c->gm_telemetry=11;
            return;
        }
        if(c->power!=PWR_RUN || c->set.protocol[0] || c->set.protocol[1]!=61 || c->set.can_opt!=158) {
            c->gm_telemetry=0;
            return;
        }
        /* Phase 5..8 negotiates one health report per two heartbeats. */
        uint8_t phase=c->gm_telemetry-1;
        if(phase<4 || !(phase&1)) send_health(c);
        if(!(phase&3)) {
            send_diag(c);
            send_can_status(c);
        }
        c->gm_telemetry=(phase&4)+((phase+1)&3)+1;
    }
    else if(p[0]==0xAA) {
        switch(p[1]) {
        case 0x63: c->gate=false; break;
        case 0x90:
            stock_reset_b(c); c->gate=false;
            timer_arm(c,250); c->silent=true; c->sound_due=true; c->sound_at=c->now;
            break;
        case 0x72: pa13_pulse(c,40); break;
        case 0x5A: c->handshake=3; break;
        case 0x5B: if(prev==3) c->handshake=4; break;
        case 0x5C:
            /* Stock sets B8E, then mutes PB6 and cycles host power. */
            if(prev==4 && !veh_moving(c)) ask_reboot(c);
            break;
        case 0x92:
            /* 3E60 extends PB6's inhibit. It does not assert either mute. */
            if(c->ready && c->out.unmute==PIN_LOW &&
               (!c->temp_mute_until || (int32_t)(c->temp_mute_until-c->now)<1000))
                c->temp_mute_until=(c->now+1000u)|1u;
            break;
        default: power_command(c,p[1]); break;
        }
    }
    else if(p[0]==0x56) {
        if(p[1]==0xAA) c->handshake=1;
        else if(p[1]==0x55 && prev==1) c->handshake=2;
        else if((p[1]==0x11 || p[1]==0x12) && prev==2) {
            c->host_hold_s=c->paused_hold_s ? c->paused_hold_s : 1201;
            c->paused_hold_s=0;
        }
    }
    else if(p[0]==0x20 || (p[0]>=0x30 && p[0]<=0x33)) {
        /* 4B18 writes individual fields without restarting the seconds tick. */
        unsigned slot=p[0]==0x20 ? 3 : p[0]==0x30 ? 4 : p[0]-0x31;
        c->rtc[slot]=p[1]; c->rtc_set=true;
    }
    else if(p[0]==0) state_command(c,p[1]);
    else if(p[0]==9) { if(c->gate) ir_enqueue(c,infrared_word(p[1])); }
    else if(p[0]==0x10) { if(c->gate) steering_command(c,p[1]); }
    else if(p[0]==2 && p[1]>=0xA0 && p[1]<=0xA4) {
#if OPENFYT_TV_IR
        c->tv_c89=(uint8_t)(p[1]==0xA1 ? 0 : p[1]-0xA0);
#endif
        event(c,2,0xA0,(uint8_t)(p[1]==0xA1 ? 0 : p[1]-0xA0));
    }
    else if(PLATFORM_L6315 && ((p[0]>=0x11 && p[0]<=0x1D) || (p[0]>=0x80 && p[0]<=0x8A))) {
        if(c->gate) steering_store(c,p[0]<0x80 ? p[0]-0x11 : p[0]-0x80+13);
    }
    else if(p[0]==0x7A) { put(c,&c->set.can_opt,p[1]); ev(c,0x7A,c->set.can_opt); }
    else {
        uint8_t code=key_lookup(p[0],p[1]);
        if(code!=NONE && !power_table_held(c)) key_code(c,code);
    }
}
APART static void cmd_hi(Core *c, uint8_t op, const uint8_t *p, unsigned n) {
    Settings *s=&c->set;
    switch(op) {
    case 0xC1: if(FEATURE_PANEL_LEARNING || p[0]==4) panel_command(c,p[0]); break;
    case 0xC2: if(FEATURE_PANEL_LEARNING && c->panel_learning) c->panel_pending=p[0]; break;
    case 0xC5: send(c,0xC5,(const uint8_t *)s->panel,sizeof s->panel); break;
    case 0xC6:
        if(PLATFORM_L6315 || n<1) break;         /* What a short write leaves out reads as zero. */
        for(unsigned i=0;i<sizeof s->panel;++i) put(c,(uint8_t *)s->panel+i,(uint8_t)(i<n ? p[i] : 0));
        panel_list(c); break;
    case 0xE6: {                                 /* A screen position, sent on as infrared. */
        if(!FEATURE_TOUCH_IR) break;
        c->touch_ir=0; c->touch_delay=0;
        if(c->soft || c->power!=PWR_RUN || c->out.host_power==PIN_LOW) break;
        uint32_t x=(uint32_t)p[0]<<8|p[1], y=(uint32_t)p[2]<<8|p[3];
        if(x<=800 && y<=480 && (c->touch_c2c || x>100 || y>100)) {
            c->touch_ir=0x55AAu|(((y*8703u)>>14)<<8|((x*167091u)>>19))<<16;
            c->touch_delay=c->touch_c2c ? 0 : 100;
        }
        break;
    }
    case 0xE7:
        if(!p[1]) {
            if(p[0]) {
                ev0(c,5);
                uint8_t t=(uint8_t)(c->host_silent ? 10 : 0);
                timer_arm(c,t); c->host_silent=false;
            }
        }
        break;
    case 0xE4: stock_e4(c,p); break;
    case 0xE9: bus_send(c,p,n); break;
    case 0xEB:
        if(n>=2 && !(p[0]|(p[1]^1)) && !veh_moving(c)) {
            log_event(c,EVT_BOOTLOADER,0); c->out.bootloader=true;
        }
        break;
    case 0xF0:
        c->gm_telemetry=0;
        if(FEATURE_CAN && FEATURE_GM_TELEMETRY && !c->native_reply && n>=2 && p[0]==61 && p[1]==158) {
            if(n==2) c->gm_telemetry=1;
            else if(n==3 && p[2]==2) c->gm_telemetry=5;
            else if(n==3 && (!p[2] || p[2]==3)) {
                c->gm_ack_mode=c->set.can_cfg.auto_ack_ms;
                if(stock_ready(c)) {
                    c->gm_telemetry=p[2]==3 ? 10 : 9;
                    c->gm_beat_at=c->now;
                    send3(c,0xF0,61,158,p[2]);
                }
            }
        }
        send_health(c); break;            /* Extensions, not stock requests. */
    case 0xF1: policy_command(c,p,n); break;
    case 0xF2: send_diag(c); break;
    case 0xF3: send_blackbox(c,n==1 && p[0]==2); break;
    case 0xF4: maint_command(c,p,n); break;
    case 0xF5: if(FEATURE_CAN) can_command(c,p,n); break;
    case 0xF6: if(FEATURE_POWER) power_mgr_cmd(c,p,n); break;
    default: break;
    }
}
APART static void command(Core *c, uint8_t op, const uint8_t *p, unsigned n) {
    Settings *s=&c->set;
    /* Validate before dispatch. A short frame cannot borrow bytes from a
     * previous command, even when the previous checksum was invalid. */
    uint8_t heard=HEARD_OTHER;
    if(op<0xF0 && op!=0xC5) {
        if(!n || (op==0x32 && (n&1)) || (op==0xB6 && !p[0] && n<4)) return;
        /* Share the length lookup with trial classification. All settings
         * commands precede the non-settings entries. */
        static const uint8_t minimum[][2]={
            {6,2},{0x0A,1},{0x0B,2},{0x0C,2},{0x32,1},{0x61,2},{0x67,3},
            {0x7E,3},{0x7F,2},{0xB6,1},
            {1,2},{0x0D,6},{0x74,2},{0xE4,2},{0xE6,4},{0xE7,2},{0xEB,2}
        };
        for(unsigned i=0;i<sizeof minimum/sizeof *minimum;++i) {
            if(op!=minimum[i][0]) continue;
            if(n<minimum[i][1]) return;
            if(i<10) heard=HEARD_SETTING;
            break;
        }
        if(op==1) {
            if(p[0]==0xAA && (p[1]==0x56 || p[1]==0x60)) heard=HEARD_UP;
            else heard=!(p[0]|p[1]) ? HEARD_INIT : HEARD_STATE;
        }
    }
    if(c->power>=PWR_RUN && c->power<PWR_SLEEP) alive(c);
    if((op<0xF0 || op>0xF6) && op!=0xEB) c->heard|=heard;
    if(op>=0xC0) { cmd_hi(c,op,p,n); return; }
    switch(op) {
    case 0x01: cmd_01(c,p,n); break;
    case 0x06:
        if(p[0]==0x20 && p[1]!=NONE) { c->heartbeat=p[1]; c->heartbeat_at=c->now; break; }
        if(PLATFORM_L6315 || p[0]<0x23 || p[0]>0x26 || p[1]>=(p[0]&1 ? 24 : 60)) break;
        put(c,&s->window[p[0]-0x23],p[1]); send2(c,6,p[0],p[1]); break;
    case 0x0A: put(c,&s->mask,p[0]); send3(c,0x0A,p[0],0,0); break;
    case 0x0B:
        if(p[0]==2) c->player_flags=(uint8_t)((c->player_flags&0x7F)|(p[1] ? 0x80 : 0));
        if(p[0]==3 && p[1]<=100) { put(c,&s->vcom,p[1]); send2(c,0x0B,4,p[1]); }
        else if(p[0]==5 && p[1]<4) { put(c,&s->avdd,p[1]); send2(c,0x0B,6,p[1]); }
        break;
    case 0x0C: {
        if(p[0]>15) break;
        uint8_t bit=(uint8_t)(1u<<p[0]%8), *b=&s->bits[p[0]/8];
        put_bit(c,b,bit,p[1]!=0); send2(c,0x0C,p[0],p[1]!=0); break;
    }
    case 0x0D:
        memcpy(c->rtc,p,6);
        c->rtc_set=true; c->rtc_ms=0;
        break;
    case 0x30:
        if(p[0]!=c->sound_arg) { c->sound_arg=p[0]; timer_arm(c,0); }
        break;
    case 0x74: stock_74(c,p,n); break;
    case 0x32: {
        if(PLATFORM_L6315) break;
        for(unsigned i=0;i<n;i+=2) {
            uint8_t key=p[i];
            if(key>=KEYS) continue;
            uint8_t mode=(uint8_t)(key==0 ? 2 : p[i+1]);
            put(c,&s->mode[key],mode); send2(c,0x33,key,mode);
        }
        break;
    }
    case 0x35: if(!PLATFORM_L6315) steering_store(c,p[0]); break;
    case 0x61:
        /* As the original: repeating the present protocol keeps the 7A option and gets no answer. */
        if(p[0]==s->protocol[0] && p[1]==s->protocol[1]) break;
        put(c,&s->protocol[0],p[0]); put(c,&s->protocol[1],p[1]);
        put(c,&s->can_opt,0);
        send(c,0x61,p,2); ev(c,0x7A,0); break;
    case 0x67:
        /* What is queued already leaves at the old speed, and what follows waits for the new one. */
        if(FEATURE_CAN && FEATURE_CAN_AUTOBAUD && c->bus_probe_state==1) bus_probe_stop(c,0);
        { uint32_t b=baud_of(p); enqueue_baud(c,b); c->bus_baud=b; }
        send(c,0x67,p,3); break;
    case 0x76:
        /* Stock 0x76: drive PA13 high, then keep it high for max(old, arg) 100 ms ticks. */
        pa13_pulse(c,p[0]);
        break;
    case 0x7C: if(!s->policy.fan_on_c) c->out.fan=p[0] ? PIN_HIGH : PIN_LOW; break;
    case 0x7E:
        put_all(c,s->threshold,p+1,2);
        send3(c,0x7E,2,p[1],p[2]); break;
    case 0x7F: {
        unsigned minutes=(unsigned)p[0]<<8|p[1];
        const PowerPolicy *pp=power_cfg(c);
        unsigned cap=!power_policy_is_stock(pp) || (pp->flags&(PWR_FLAG_LOW_BATT_DEEP|PWR_FLAG_SLEEP_ADC)) ? 30u : 65535u;
        if(minutes>cap) minutes=cap;
        /* With the ignition on: the delay for the next ignition-off only. Already off: suspend soon. */
        if(c->acc) {
            c->acc_off_min=(uint16_t)minutes;
            if(minutes) {
                uint16_t sec=(uint16_t)(minutes*60u);
                power_set_host_grace(c,(uint32_t)sec*1000u-(sec ? 2000u : 0u));
            }
            else { c->pm.host_grace=false; power_set_off_limit(c,power_eff_rap_ms(c),SHUT_ACC_TIMEOUT); }
        }
        else if(!p[0]) power_set_off_limit(c,age(c,c->off_since)+1500u,SHUT_HOST_SOFT);
        else c->acc_off_min=(uint16_t)minutes;
        break;
    }
    case 0xB6:
        if(!p[0]) put_all(c,s->tuple+1,p+1,3);
        put(c,&s->tuple[0],p[0]); send(c,0xB5,s->tuple,4); break;
    default: break;                              /* Listed in the specification. */
    }
}
/* Tries every start position, so a damaged header cannot hide a following frame. */
static void parse(Core *c) {
    unsigned at=0, end=c->rx_length, candidates=0, work=PARSE_WORK;
    bool exhausted=false;
    while(at<end) {
        if(!work || candidates>=PARSE_CANDIDATES) { exhausted=true; break; }
        --work;
        unsigned skip=1, have=end-at;
        const uint8_t *r=c->rx+at;
        if(r[0]==0x88 && (have<2 || r[1]==0x55)) {
            ++candidates;
            if(have<4) break;
            unsigned length=(unsigned)r[2]<<8|r[3];
            if(length && length<=FRAME_MAX) {
                if(have<length+5) break;
                if(have<7 && !(r[4]>=0xF0 && r[4]<=0xF7)) break;
                uint8_t check=r[2]^r[3];
                for(unsigned i=0;i<length;++i) check^=r[4+i];
                if(check==r[length+4]) {
                    if(r[4]==0xF7) {
                        if(length>=5 && r[5]=='O' && r[6]=='F' && r[7]==1 && r[8]>=0xF0 && r[8]<=0xF6
                                && !(r[8]==0xF4 && length>5 && r[9]==4)) {
                            c->native_reply=true;
                            command(c,r[8],r+9,length-5);
                            c->native_reply=false;
                        }
                    } else command(c,r[4],r+5,length-1);
                    skip=length+5;
                } else ++c->bad_frames;
            } else ++c->bad_frames;
        }
        at+=skip;
    }
    /* Moved once: a shift for each byte skipped takes 12 ms after a damaged long frame. */
    if(!exhausted && at) discard_prefix(c->rx,at,end-at);
    c->rx_length=(uint16_t)(exhausted ? end : end-at);
    if(exhausted) c->rx_at=c->now;
}
void core_byte(Core *c, uint8_t value) {
    if(c->rx_length==sizeof c->rx) {
        /* Take any complete frame at the front before discarding the overflow. */
        parse(c);
        if(c->rx_length==sizeof c->rx) {
            unsigned at=c->rx_length-1u;
            while(at && !(c->rx[at]==0x88 && (at+1u==c->rx_length || c->rx[at+1]==0x55))) --at;
            if(at) {
                c->rx_length=(uint16_t)(c->rx_length-at);
                discard_prefix(c->rx,at,c->rx_length);
            } else c->rx_length=0;
        }
    }
    c->rx[c->rx_length++]=value; c->rx_at=c->now;
    parse(c);
}

/* -- Vehicle adapter --------------------------------------------------
 * Bytes go to the host unchanged and in order by default. Frames are recognised
 * according to can_cfg.profile (0 = auto/stock-compatible) to choose where a
 * block ends, validate checksums under POLICY_BUS_CHECK, optionally auto-ACK,
 * shape traffic, or extract vehicle signals/SWC keys directly on the MCU. */
static unsigned host_queue(const Core *c) { return (uint16_t)(c->tx_head-c->tx_tail); }
static void bus_remove(Core *c, unsigned at, unsigned n) {
    c->bus_length=(uint16_t)(c->bus_length-n);
    discard_prefix(c->bus_rx+at,n,c->bus_length-at);
}
static void bus_count_drop(Core *c, unsigned n) {
    count(&c->bus_rx_dropped);
    c->bus_rx_dropped_bytes=sat16((uint32_t)c->bus_rx_dropped_bytes+n);
}
static void bus_emit(Core *c, unsigned n, bool priority) {
    unsigned limit=priority ? (TX_SIZE-64u) : BUS_TX_LIMIT;
    if(host_queue(c)+n+6>limit) {
        ++c->dropped; bus_count_drop(c,n);
    } else {
        send(c,0xE9,c->bus_rx,n);
    }
    bus_remove(c,0,n);
    c->bus_frame=(uint16_t)(c->bus_frame>n ? c->bus_frame-n : 0);
}
void core_bus_flush(Core *c) {
    if(c->bus_frame) bus_emit(c,c->bus_frame,false);
}
void core_bus_reset(Core *c) {
    if(c->bus_length) bus_count_drop(c,c->bus_length);
    c->bus_length=c->bus_frame=c->bus_searched=0; c->bus_resync=false;
    can_signals_clear(c);
}
static bool checks_bus(const Core *c) { return c->set.policy.flags&POLICY_BUS_CHECK; }
static bool chk_match(uint8_t mode, const uint8_t *p, unsigned start, unsigned end, bool tl_default) {
    if(mode==1) return true;
    uint8_t sum=0, xr=0;
    for(unsigned i=start;i<end;++i) { sum=(uint8_t)(sum+p[i]); xr^=p[i]; }
    uint8_t got=p[end];
    if(mode==2) return got==sum;
    if(mode==3) return got==xr;
    if(mode==4) return got==(uint8_t)~sum;
    if(mode==5) return got==(uint8_t)(sum-1) || got==sum || got==xr || got==(uint8_t)~sum;
    if(tl_default) return got==(uint8_t)~sum || got==sum;
    return got==(uint8_t)(sum-1);
}
static int slcan_hex(uint8_t ch) {
    if(ch>='0' && ch<='9') return ch-'0';
    if(ch>='A' && ch<='F') return ch-'A'+10;
    if(ch>='a' && ch<='f') return ch-'a'+10;
    return -1;
}
/* Validates an ASCII SLCAN line ending in '\r'. Optionally extracts low ID byte + binary payload. */
STOCK_GCC_INLINE(static) bool slcan_parse(const uint8_t *p, unsigned n, uint8_t *out_type, uint8_t *out_data, unsigned *out_len) {
    if(n<2 || p[n-1]!='\r') return false;
    uint8_t cmd=p[0], lc=cmd|0x20u;
    if(lc=='t' || lc=='r') {
        unsigned id_chars=(cmd&0x20u) ? 3u : 8u;
        if(n<id_chars+3u) return false;
        uint8_t low_id=0;
        for(unsigned i=1;i<=id_chars;++i) {
            int v=slcan_hex(p[i]);
            if(v<0) return false;
            low_id=(uint8_t)((low_id<<4)|(uint8_t)v);
        }
        int dlc=slcan_hex(p[1u+id_chars]);
        if((unsigned)dlc>8u) return false;
        unsigned dbytes=(lc=='t') ? (unsigned)dlc : 0u;
        if(n!=id_chars+3u+dbytes*2u) return false;
        for(unsigned i=0;i<dbytes;++i) {
            int hi=slcan_hex(p[id_chars+2u+i*2u]), lo=slcan_hex(p[id_chars+3u+i*2u]);
            if((hi|lo)<0) return false;
            if(out_data) out_data[i]=(uint8_t)((hi<<4)|lo);
        }
        if(out_type) *out_type=low_id;
        if(out_len) *out_len=dbytes;
        return true;
    }
    if(n<=4 && (cmd=='O' || cmd=='C' || cmd=='S' || cmd=='V' || cmd=='N' || cmd=='F' || cmd=='Z')) {
        if(out_len) *out_len=0;
        return true;
    }
    return false;
}
static uint8_t crc8_smbus(const uint8_t *p, unsigned n) {
    uint8_t crc=0;
    for(unsigned i=0;i<n;++i) {
        crc^=p[i];
        for(unsigned b=0;b<8;++b) crc=(uint8_t)((crc&0x80u) ? (((unsigned)crc<<1)^0x07u) : ((unsigned)crc<<1));
    }
    return crc;
}
static bool is_single_ack(const Core *c, const uint8_t *p, unsigned have) {
    uint8_t prof=can_cfg(c)->profile;
    /* Only auto and the paired/2E protocols have out-of-band ACKs. */
    if(prof>CAN_PROF_55AA_TL && prof!=CAN_PROF_A55A) return false;
    uint8_t v=p[0];
    if(v==0xFF || v==0xF0 || v==0xF3) return true;
    if(prof!=CAN_PROF_AUTO)
        return v==0xF1 || v==0xF2 || (v==0xFC && prof==CAN_PROF_2E);
    return v==0xFC && (c->bus_det_profile==CAN_PROF_2E || (have>=2 && p[1]==0x2E));
}
static bool fd_chk16(const uint8_t *p, unsigned len_byte) {
    uint16_t s1=0;
    for(unsigned i=1;i<len_byte;++i) s1=(uint16_t)(s1+p[i]);
    uint16_t s0=(uint16_t)(s1+p[0]);
    uint16_t got=(uint16_t)(((uint16_t)p[len_byte]<<8)|p[len_byte+1]);
    return got==s1 || got==s0;
}
static unsigned pair_expected(const Core *c, const uint8_t *p, unsigned have, uint8_t prof_lt, uint8_t prof_tl) {
    uint8_t prof=can_cfg(c)->profile;
    if(prof==prof_tl) return have<4 ? have+1 : p[3]+5u;
    if(prof==prof_lt) return have<3 ? have+1 : p[2]+5u;
    /* CAN_PROF_AUTO: disambiguate [len,type] vs [type,len] using length + checksum match. */
    if(have<4) return have+1;
    unsigned lt=p[2]+5u, tl=p[3]+5u;
    if(tl<=sizeof c->bus_rx && have>=tl && chk_match(c->set.policy.bus_sum,p,2,tl-1,true)) return tl;
    if(lt<=sizeof c->bus_rx && have>=lt && chk_match(c->set.policy.bus_sum,p,2,lt-1,false)) return lt;
    if(c->bus_det_profile==prof_tl) return tl;
    if(lt>sizeof c->bus_rx && tl<=sizeof c->bus_rx) return tl;
    if(tl<lt && tl<=sizeof c->bus_rx) return tl;
    return lt;
}
typedef struct { uint8_t s0, s1, lt, tl; } SyncPair;
/* Bits 4 and 3 distinguish the four adapter sync bytes. Other bytes
 * alias these slots, so always validate the complete first byte too. */
_Static_assert(CAN_PROF_AUTO==0,"An unused TL slot can match only automatic mode");
static const SyncPair bus_syncs[4]={
    {0xA5, 0x5A, CAN_PROF_A55A, 0},
    {0xAA, 0x55, CAN_PROF_AA55_LT, CAN_PROF_AA55_TL},
    {0x55, 0xAA, CAN_PROF_55AA_LT, CAN_PROF_55AA_TL},
    {0x5A, 0xA5, CAN_PROF_5AA5, 0},
};
static const SyncPair *bus_find_sync(uint8_t prof, const uint8_t *p, unsigned have) {
    const SyncPair *s=&bus_syncs[(p[0]>>3)&3u];
    if(p[0]==s->s0 && (prof==CAN_PROF_AUTO || prof==s->lt || prof==s->tl))
        return (have<2 || p[1]==s->s1) ? s : 0;
    return 0;
}
static bool bus_start_byte(uint8_t v) {
    return v==0x2E || v==0x5A || v==0xA5 || v==0xAA || v==0x55;
}
/* Length of the frame that starts here, have+1 while its length is still to come, or 0. */
static unsigned bus_expected(const Core *c, const uint8_t *p, unsigned have) {
    uint8_t prof=can_cfg(c)->profile;
    unsigned want=0;
    if(prof==CAN_PROF_RAW) return 0;
    if(prof==CAN_PROF_SLCAN || prof==CAN_PROF_STX_ETX) {
        bool stx=prof==CAN_PROF_STX_ETX;
        if(stx && p[0]!=2) return 0;
        uint8_t end=stx ? 3 : '\r';
        for(unsigned i=stx ? 2u : 0u;i<have;++i) if(p[i]==end) return i+1;
        return have<sizeof c->bus_rx ? have+1u : 0;
    }
    if(prof==CAN_PROF_BIN_CAN) {
        /* Compact binary CAN 2.0B/FD: AA FD <flags> <id:4> <dlc:0..64> <data:dlc> <crc8> */
        if(p[0]!=0xAA) return 0;
        if(have<2) return 2;
        if(p[1]!=0xFD) return 0;
        if(have<8) return have+1u;
        return p[7]<=64u ? p[7]+9u : 0u;
    }
    const SyncPair *sp;
    /* First, because 2E is neither an ACK nor a sync byte and this runs for every byte received. */
    if(p[0]==0x2E && (prof==CAN_PROF_AUTO || prof==CAN_PROF_2E)) {
        if(have<3) return have+1;
        want=p[2]+4u;
    } else if(is_single_ack(c,p,have)) return 1;
    else if((sp=bus_find_sync(prof,p,have))!=0) {
        if(have<2) return have+1;
        if(sp->tl) want=pair_expected(c,p,have,sp->lt,sp->tl);
        else { if(have<3) return have+1; want=p[2]+5u; }
    } else if(p[0]>=0xFC && (prof==CAN_PROF_AUTO || prof==CAN_PROF_FD)) {
        if(have<2) return have+1;
        if(p[1]>=3 && p[1]+2u<=sizeof c->bus_rx) {
            unsigned w8=p[1]+1u, w16=p[1]+2u;
            uint8_t mode=c->set.policy.bus_sum;
            if(have<w8) return w8;
            if(have>=w16) return fd_chk16(p,p[1]) ? w16 : w8;
            /* If byte w8-1 could be the high byte of a 16-bit sum, wait 1 byte to check fd_chk16. */
            if(p[w8-1]<=(uint8_t)(((w8-1u)*255u)>>8)) return w16;
            if(mode!=1 && chk_match(mode,p,1,w8-1,false)) return w8;
            if((prof==CAN_PROF_AUTO || mode==1) && chk_match(5,p,1,w8-1,false)) return w8;
            return w16;
        }
    }
    return want<=sizeof ((Core *)0)->bus_rx ? want : 0;
}
/* True when p[0..] starts a checksummed frame format that POLICY_BUS_CHECK must enforce
 * even on truncation or overlong length bytes. */
static bool bus_checked_start(const Core *c, const uint8_t *p, unsigned have) {
    uint8_t prof=can_cfg(c)->profile;
    if(prof==CAN_PROF_RAW) return false;
    if(prof==CAN_PROF_SLCAN) return true;
    if(prof==CAN_PROF_STX_ETX) return p[0]==0x02;
    if(prof==CAN_PROF_BIN_CAN) return p[0]==0xAA && (have<2 || p[1]==0xFD);
    if(prof==CAN_PROF_FD) return c->set.policy.bus_sum!=1 && p[0]>=0xFC;
    if(p[0]==0x2E && (prof==CAN_PROF_AUTO || prof==CAN_PROF_2E)) return true;
    if(c->set.policy.bus_sum==1) return false;
    return bus_find_sync(prof,p,have)!=0;
}
static bool sync_is_tl(uint8_t prof, uint8_t mode, const SyncPair *sp, const uint8_t *p, unsigned n) {
    return sp->tl && ((prof==sp->tl) ||
        (prof==CAN_PROF_AUTO && p[3]+5u==n && (p[2]+5u!=n || !chk_match(mode,p,2,n-1,false))));
}
typedef struct { const uint8_t *data; unsigned len; uint8_t prof, type, slcan[8]; } BusMeta;
/* All callers have already matched bus_expected(), or the isolated 8-bit
 * FD timeout form. Decode and verify using the same length convention.
 * A valid ACK/control line has no signal payload and leaves prof zero. */
APART static bool bus_decode(const Core *c, const uint8_t *p, unsigned n, BusMeta *m) {
    uint8_t prof=can_cfg(c)->profile, mode=c->set.policy.bus_sum;
    if(prof==CAN_PROF_SLCAN) {
        if(!slcan_parse(p,n,&m->type,m->slcan,&m->len)) return false;
        if((p[0]|0x20u)=='t') { m->prof=prof; m->data=m->slcan; }
        return true;
    }
    if(prof==CAN_PROF_BIN_CAN) {
        m->prof=prof; m->type=p[6]; m->data=p+8; m->len=p[7];
        return p[n-1]==crc8_smbus(p+2,n-3);
    }
    if(prof==CAN_PROF_STX_ETX) {
        m->prof=prof; m->type=p[1]; m->data=p+2;
        m->len=n-3u;
        if(mode==1) return true;
        if(!m->len) return false;
        --m->len;
        return chk_match(mode,p,1,n-2,false);
    }
    if(n==1) return true;
    if(p[0]==0x2E) {
        m->prof=CAN_PROF_2E; m->type=p[1]; m->data=p+3; m->len=p[2];
        return chk_match(4,p,1,n-1,false);
    }
    if(p[0]>=0xFC) {
        bool wide=n==p[1]+2u;
        m->prof=CAN_PROF_FD; m->type=p[2]; m->data=p+3; m->len=n-4u-wide;
        return prof!=CAN_PROF_FD || (wide ? fd_chk16(p,p[1]) : chk_match(mode,p,1,n-1,false));
    }
    const SyncPair *sp=bus_find_sync(prof,p,n);
    if(!sp) return false;
    bool tl=sync_is_tl(prof,mode,sp,p,n);
    m->prof=tl ? sp->tl : sp->lt;
    m->type=p[tl ? 2 : 3]; m->data=p+4; m->len=n-5;
    return chk_match(mode,p,2,n-1,tl);
}
static bool bus_intact(const Core *c, const uint8_t *p, unsigned n) {
    BusMeta ignored;
    return bus_decode(c,p,n,&ignored);
}
static uint16_t frame_hash16(const uint8_t *p, unsigned n) {
    uint16_t h=0xFFFFu;
    for(unsigned i=0;i<n;++i) {
        h=(uint16_t)(h^p[i]);
        for(unsigned b=0;b<8;++b) h=(uint16_t)((h>>1)^(h&1 ? 0xA001u : 0u));
    }
    return h;
}
/* Evaluate MCU-side CAN signal rules, traffic shaping, auto-ACK, and tap on a complete frame.
 * Returns: 0 = forward normally, 1 = forward high-priority, 2 = drop/suppress forwarding, 3 = bad checksum. */
static uint8_t bus_process_frame(Core *c, const uint8_t *p, unsigned n) {
    BusMeta m={0};
    bool intact=bus_decode(c,p,n,&m);
    if(!intact && checks_bus(c)) return 3;
    c->bus_resync=false;
    if(n==1) return 0;
    bool crc_ok=intact && m.prof;
    ++c->bus_rx_frames;
    c->bus_last_len=(uint8_t)(n>255 ? 255 : n);
    for(unsigned i=0;i<8;++i) c->bus_last_frame[i]=i<n ? p[i] : 0;
    if(crc_ok) {
        ++c->bus_valid_frames;
        c->bus_last_valid=c->now;
        c->bus_det_profile=m.prof;
        c->bus_baud_mismatch=false;
    }
    bus_tap_emit(c,0,(uint8_t)(crc_ok ? 1u : 0u),p,n);
    /* Auto-ACK / Fallback-ACK for checksum-verified FYT CAN-box frames. */
    bool ack_prof=(m.prof==CAN_PROF_2E || m.prof==CAN_PROF_5AA5 || m.prof==CAN_PROF_AA55_LT ||
        m.prof==CAN_PROF_AA55_TL || m.prof==CAN_PROF_55AA_LT || m.prof==CAN_PROF_55AA_TL || m.prof==CAN_PROF_A55A);
    if(crc_ok && can_cfg(c)->auto_ack_ms && ack_prof) {
        if(can_cfg(c)->auto_ack_ms==1) {
            bus_send_raw(c,&bus_ack_byte,1,false);
            count(&c->bus_auto_acks);
            if(c->bus_ack_dedup_cnt<255) ++c->bus_ack_dedup_cnt;
            c->bus_ack_dedup_until=(c->now+150u)|1u;
            c->bus_ack_due=false;
        } else {
            /* Counts from the first frame without an answer. Later ones must not put it off. */
            if(!c->bus_ack_due) c->bus_ack_at=c->now+can_cfg(c)->auto_ack_ms;
            c->bus_ack_due=true;
        }
    }
    uint8_t action=0;
    if(crc_ok) {
        /* Traffic shaping filters (priority / dedup / drop). */
        if(FEATURE_CAN && FEATURE_CAN_FILTERS && c->bus_has_filters) for(unsigned i=0;i<CAN_FILTERS;++i) {
            const CanFilter *f=&can_cfg(c)->filters[i];
            if(!f->action || f->type!=m.type) continue;
            if(f->action==CAN_FILT_DROP) { count(&c->bus_filtered_dropped); return 2; }
            if(f->action==CAN_FILT_PRIORITY) { action=1; break; }
            if(f->action==CAN_FILT_DEDUP) {
                uint16_t h=frame_hash16(p,n);
                uint32_t iv=f->interval ? (uint32_t)f->interval*100u : 1000u;
                if(c->dedup_len[i]==(uint8_t)n && c->dedup_crc[i]==h && age(c,c->dedup_at[i])<iv) {
                    count(&c->bus_dedup_dropped);
                    return 2;
                }
                c->dedup_len[i]=(uint8_t)n; c->dedup_crc[i]=h; c->dedup_at[i]=c->now;
                break;
            }
        }
        /* MCU-side CAN signal extraction & SWC macro rules. */
        if(FEATURE_CAN && FEATURE_CAN_RULES && c->bus_has_rules) for(unsigned i=0;i<CAN_RULES;++i) {
            const CanRule *r=&can_cfg(c)->rules[i];
            if(!r->target || r->type!=m.type) continue;
            if(r->profile && r->profile!=m.prof) continue;
            if(r->offset>=m.len) continue;
            uint8_t val=r->mask ? (uint8_t)(m.data[r->offset]&r->mask) : m.data[r->offset];
            bool hit=(val==r->match);
            if(r->flags&2u) hit=!hit;
            switch(r->target) {
            case CAN_SIG_REVERSE: c->can_reverse=hit; c->can_rev_at=c->now; break;
            case CAN_SIG_ILLUM: c->can_night=hit; c->can_sig_at=c->now; break;
            case CAN_SIG_HANDBRAKE: c->can_handbrake_valid=true; c->can_handbrake=hit; c->can_hb_at=c->now; break;
            case CAN_SIG_DOOR_DRIVER:
                if(!c->can_door_prev && hit) power_on_door(c);
                c->can_door_prev=c->can_door_driver=hit; c->can_sig_at=c->now;
                break;
            case CAN_SIG_SWC: {
                /* For SWC: offset = key code byte, match = expected key code, arg = MCU key index (0..17).
                 * Next byte (offset+1) > 0 means pressed, 0 means released. A release sent as key code 0
                 * (or status 0 in the same frame type) also releases the active key. */
                if(val==r->match && r->offset+1u<m.len) {
                    bool down=m.data[r->offset+1u]!=0;
                    if(down) {
                        if(c->can_swc_key!=r->arg) {
                            c->can_swc_key=r->arg; c->can_swc_at=c->now; c->can_swc_latched=false;
                            beep(c); key_event(c,r->arg,false);
                        }
                    } else if(c->can_swc_key==r->arg) {
                        can_key_clear(c);
                    }
                    if(r->flags&1u) action=2;
                } else if(c->can_swc_key==r->arg && (val==0 || (r->offset+1u<m.len && m.data[r->offset+1u]==0))) {
                    can_key_clear(c);
                    if(r->flags&1u) action=2;
                }
                break;
            }
            case CAN_SIG_PDC:
                c->can_pdc_level=val; c->can_sig_at=c->now;
                break;
            case CAN_SIG_NIGHT_PANEL:
                /* Follow a level, not every frame: periodic ON frames must not undo a
                 * touch wake. An OFF frame clears the latch so the next ON edge darkens again. */
                if(hit!=c->can_night_panel) {
                    c->can_night_panel=hit;
                    c->night_dark=hit;
                }
                break;
            default: break;
            }
            if((r->flags&1u) && r->target!=CAN_SIG_SWC && hit) action=2;
        }
    }
    return action;
}
/* While the host link is behind, frames share a block, which saves six bytes for each. */
static void bus_release(Core *c) {
    if(c->bus_frame && host_queue(c)<BUS_BACKLOG) bus_emit(c,c->bus_frame,false);
    if(c->bus_length==sizeof c->bus_rx) bus_emit(c,c->bus_frame ? c->bus_frame : c->bus_length,false);
}
/* After a damaged frame, reception goes on at one of these. */
static bool bus_resumes_at(const Core *c, uint8_t v) {
    uint8_t prof=can_cfg(c)->profile;
    return bus_start_byte(v) || (prof==CAN_PROF_STX_ETX && v==0x02) || (prof==CAN_PROF_FD && v>=0xFC);
}
/* Drops the first byte of a damaged frame, then up to where another one could start. That goes on
 * until an intact frame or a pause, because the rest can contain a start byte by chance. */
static void bus_damaged(Core *c) {
    if(!c->bus_resync) count(&c->bus_bad);
    c->bus_resync=true;
    if(can_cfg(c)->profile==CAN_PROF_SLCAN) {
        unsigned n=0;
        while(c->bus_frame+n<c->bus_length) {
            uint8_t v=c->bus_rx[c->bus_frame+n++];
            if(v=='\r') { c->bus_resync=false; break; }
        }
        bus_remove(c,c->bus_frame,n);
        return;
    }
    unsigned n=1;
    while(c->bus_frame+n<c->bus_length && !bus_resumes_at(c,c->bus_rx[c->bus_frame+n])) ++n;
    bus_remove(c,c->bus_frame,n);
}
/* Does an intact frame start at p[at] and end exactly at end? The lengths are compared first,
 * because this is asked of every position and hardly ever true. */
static bool bus_ends(const Core *c, const uint8_t *p, unsigned at, unsigned end, unsigned have) {
    unsigned n=end-at, spare=n-4u-p[at+2];
    if(spare>1u && p[at+3]+5u!=n) return false;
    return bus_start_byte(p[at]) && bus_expected(c,p+at,have-at)==n && bus_intact(c,p+at,n);
}
/* Notes where a frame that starts at p[at] could end, for each place its length can be.
 * The search can then skip every byte that ends none, which in ordinary data is nearly all. */
static void bus_note_ends(Core *c, const uint8_t *p, unsigned at) {
    if(!bus_start_byte(p[at])) return;
    const unsigned ends[]={at+4u+p[at+2],at+5u+p[at+2],at+5u+p[at+3]};
    for(unsigned i=0;i<sizeof ends/sizeof *ends;++i)
        if(ends[i]<=BUS_RX_SIZE) c->bus_end_bits[ends[i]/8u]|=(uint8_t)(1u<<ends[i]%8u);
}
/* The first frame that the newest byte proves to be real: one that it completes, or with the
 * checksum filter off, one that is directly followed by such a frame. 0: none. */
static unsigned bus_completed_pos(const Core *c, const uint8_t *p, unsigned have) {
    unsigned best=0;
    for(unsigned last=1;last+4<=have;++last) {
        if(!bus_ends(c,p,last,have,have)) continue;
        if(checks_bus(c) && !best) best=last;
        for(unsigned at=1;at+4<=last && (!best || at<best);++at) if(bus_ends(c,p,at,last,have)) best=at;
    }
    return best;
}
/* If a corrupted length byte claims a long frame while real checksum-valid frames are arriving
 * behind it, find where the real frame(s) start so we do not stall later traffic for 29-47 ms.
 * Looks at everything received. bus_completed_pos does the same for one more byte. */
static unsigned bus_valid_at(const Core *c, const uint8_t *p, unsigned at, unsigned have) {
    if(at+4>have || !bus_start_byte(p[at])) return 0;
    unsigned w=bus_expected(c,p+at,have-at);
    return w>=4 && at+w<=have && bus_intact(c,p+at,w) ? w : 0;
}
static unsigned bus_corrupt_len_pos(const Core *c, const uint8_t *p, unsigned have) {
    uint8_t prof=can_cfg(c)->profile;
    if(prof==CAN_PROF_RAW || prof==CAN_PROF_SLCAN || prof==CAN_PROF_STX_ETX || prof==CAN_PROF_BIN_CAN) return 0;
    for(unsigned i=1;i+4<=have;++i) {
        unsigned w1=bus_valid_at(c,p,i,have);
        if(!w1) continue;
        if((checks_bus(c) && i+w1==have) || bus_valid_at(c,p,i+w1,have)) return i;
    }
    return 0;
}
STOCK_CLANG_APART(static) unsigned bus_recover_long(Core *c, const uint8_t *p, unsigned have) {
    unsigned at=0;
    if(c->bus_searched && c->bus_searched+1u==have) {
        bus_note_ends(c,p,have-4u);
        if(c->bus_end_bits[have/8u]>>have%8u&1u) at=bus_completed_pos(c,p,have);
    } else {
        memset(c->bus_end_bits,0,sizeof c->bus_end_bits);
        for(unsigned i=1;i+4u<=have;++i) bus_note_ends(c,p,i);
        at=bus_corrupt_len_pos(c,p,have);
    }
    c->bus_searched=(uint16_t)have;
    return at;
}
APART static bool bus_forward(Core *c, unsigned take) {
    uint8_t act=bus_process_frame(c,c->bus_rx+c->bus_frame,take);
    if(act==3) return false;
    if(act==2) { bus_remove(c,c->bus_frame,take); return true; }
    c->bus_frame=(uint16_t)(c->bus_frame+take);
    if(act==1) bus_emit(c,c->bus_frame,true);
    return true;
}
static void bus_scan(Core *c) {
    for(;c->bus_length>c->bus_frame;c->bus_searched=0) {
        const uint8_t *p=c->bus_rx+c->bus_frame;
        unsigned have=c->bus_length-c->bus_frame, want=bus_expected(c,p,have);
        if(!want && checks_bus(c) && (bus_checked_start(c,p,have) || c->bus_resync)) {
            bus_damaged(c); continue;
        }
        if(want>32 && have<want && have>=8) {
            unsigned at=bus_recover_long(c,p,have);
            if(at) {
                if(checks_bus(c)) {
                    if(!c->bus_resync) count(&c->bus_bad);
                    bus_remove(c,c->bus_frame,at);
                } else {
                    c->bus_frame=(uint16_t)(c->bus_frame+at);
                }
                continue;
            }
        }
        if(want ? have<want : have<BUS_BATCH) break;
        if(want) {
            if(!bus_forward(c,want)) bus_damaged(c);
        } else {
            c->bus_resync=false;
            c->bus_frame=c->bus_length;
        }
    }
    bus_release(c);
}
void core_bus(Core *c, uint8_t value) {
    ++c->bus_rx_bytes;
    c->bus_ever_rx=true;
    c->bus_last=c->bus_quiet_at=c->now;
    c->bus_lost=false;                           /* Here, because some profiles recognise no frames. */
    if(FEATURE_CAN && FEATURE_CAN_LOOPBACK && c->bus_lb_active) {
        if(value==bus_lb_pat[c->bus_lb_pos]) {
            if(++c->bus_lb_pos==sizeof bus_lb_pat) {
                c->bus_lb_active=false;
                send2(c,0xF5,9,0);
            }
        } else {
            c->bus_lb_active=false;
            send2(c,0xF5,9,2);
        }
        return;
    }
    if(c->bus_length==c->bus_frame) {
        if(c->bus_resync && !bus_resumes_at(c,value)) return;
        c->bus_at=c->now;
    }
    c->bus_rx[c->bus_length++]=value;
    bus_scan(c);
}
/* Scale flush timeout at low baud rates (e.g. 20 ms at 1200 bps where 1 byte = 8.3 ms). */
static uint32_t bus_flush_ms(const Core *c) {
    uint32_t b=c->out.baud ? c->out.baud : 38400u;
    uint32_t t=b<4800u ? 24000u/b : T_BUS_FLUSH;
    return t<T_BUS_FLUSH ? T_BUS_FLUSH : t;
}
/* A known frame may take as long as it needs, provided its bytes keep coming.
 * Under POLICY_BUS_CHECK, tolerate mid-frame stalls up to 60 ms before discarding. */
CLANG_NOINLINE static void bus_timeout(Core *c) {
    uint32_t flush=bus_flush_ms(c);
    uint32_t check_flush=flush<60u ? 60u : flush;
    for(;c->bus_length>c->bus_frame;c->bus_searched=0) {
        const uint8_t *p=c->bus_rx+c->bus_frame;
        unsigned have=c->bus_length-c->bus_frame, want=bus_expected(c,p,have);
        uint32_t wait=(checks_bus(c) && want) ? check_flush : flush;
        if(age(c,want ? c->bus_last : c->bus_at)<wait) break;
        /* An isolated 8-bit FD frame whose checksum byte was small (<= max_hi) waited for a 16-bit low byte. */
        if(p[0]>=0xFC && (can_cfg(c)->profile==CAN_PROF_AUTO || can_cfg(c)->profile==CAN_PROF_FD) &&
           have>=4 && have==p[1]+1u && bus_forward(c,have)) continue;
        if(checks_bus(c) && (bus_checked_start(c,p,have) || c->bus_resync)) { bus_damaged(c); bus_scan(c); continue; }
        c->bus_frame=c->bus_length;
    }
    if(age(c,c->bus_last)>=(checks_bus(c) ? check_flush : flush)) c->bus_resync=false;
    bus_release(c);
}
/* Encode error class in top 2 bits (0=OVF, 1=ORE, 2=FE, 3=NE) + 6-bit saturated count (1..63).
 * Also log RX/TX drops (EVT_BUS_DROP) and damaged frames (EVT_BUS_BAD) once per drive/rearm. */
STOCK_CLANG_APART(static) void bus_report(Core *c) {
    const uint16_t now[4]={c->health.bus_ovf,c->health.bus_ore,c->health.bus_fe,c->health.bus_ne};
    static const uint8_t limit[4]={1,16,16,32};
    for(unsigned i=0;i<4 && !c->bus_fe_logged;++i) {
        unsigned more=(uint16_t)(now[i]-c->bus_base[i]);
        if(more<limit[i]) continue;
        c->bus_fe_logged=true;
        if(i==2 && !c->bus_valid_frames) {
            c->bus_baud_mismatch=true;
            if(FEATURE_CAN_AUTOBAUD && (can_cfg(c)->flags&CAN_FLAG_AUTO_BAUD) && c->bus_probe_state==0) bus_probe_start(c);
        }
        uint8_t cnt=(uint8_t)(more>63u ? 63u : more);
        log_event(c,EVT_BUS_ERR,(uint8_t)((i<<6)|cnt));
    }
    if(!c->bus_drop_logged) {
        unsigned rx_more=(uint16_t)(c->bus_rx_dropped-c->bus_drop_base[0]);
        unsigned tx_more=(uint16_t)(c->bus_tx_dropped-c->bus_drop_base[1]);
        if(rx_more) {
            c->bus_drop_logged=true;
            log_event(c,EVT_BUS_DROP,(uint8_t)(rx_more>127u ? 127u : rx_more));
        } else if(tx_more) {
            c->bus_drop_logged=true;
            log_event(c,EVT_BUS_DROP,(uint8_t)(0x80u|(tx_more>127u ? 127u : tx_more)));
        }
    }
    if(!c->bus_bad_logged) {
        unsigned bad_more=(uint16_t)(c->bus_bad-c->bus_bad_base);
        if(bad_more) {
            c->bus_bad_logged=true;
            log_event(c,EVT_BUS_BAD,(uint8_t)(bad_more>255u ? 255u : bad_more));
        }
    }
}
void bus_rearm(Core *c) {
    c->bus_base[0]=c->health.bus_ovf; c->bus_base[1]=c->health.bus_ore;
    c->bus_base[2]=c->health.bus_fe;  c->bus_base[3]=c->health.bus_ne;
    c->bus_drop_base[0]=c->bus_rx_dropped; c->bus_drop_base[1]=c->bus_tx_dropped;
    c->bus_bad_base=c->bus_bad;
    c->bus_fe_logged=c->bus_drop_logged=c->bus_bad_logged=false;
}
static const uint8_t probe_bauds_1200[]={32, 16, 48, 96, 192, 8}; /* Multiples of 1200 bps. */
static void bus_probe_next(Core *c) {
    c->bus_probe_baud=(uint32_t)probe_bauds_1200[c->bus_probe_idx]*1200u;
    bus_probe_arm(c);
    enqueue_baud(c,c->bus_probe_baud);
    c->out.baud=c->bus_probe_baud;
}
static void bus_probe_start(Core *c) {
    c->bus_probe_saved_baud=c->bus_baud;
    c->bus_probe_idx=0; c->bus_probe_state=1;
    bus_probe_next(c);
}
static void bus_probe_stop(Core *c, uint8_t state) {
    c->bus_probe_state=state;
    if(state==2) {
        uint32_t b=c->bus_probe_baud;
        uint8_t raw[3]={(uint8_t)(b>>16),(uint8_t)(b>>8),(uint8_t)b};
        put_all(c,c->set.baud,raw,3);
        c->bus_baud=b;
        c->bus_baud_mismatch=false;
        log_event(c,EVT_BUS_BAUD,probe_bauds_1200[c->bus_probe_idx]);
    } else if(c->bus_probe_saved_baud) {
        enqueue_baud(c,c->bus_probe_saved_baud);
    }
}
static void bus_service(Core *c) {
    /* Host vehicle state and MCU-extracted CAN signals expire after 5 s of silence (or on ignition off). */
    if(c->veh_host_valid && age(c,c->veh_host_at)>=5000u) {
        c->veh_host_valid=false; c->veh_host_flags=0; c->veh_speed_kmh=0;
    }
    if(c->power!=PWR_RUN || (!c->acc && !power_rap_keep_on(c))) {
        can_levels_clear(c);                     /* Not the door edge: a door held open is one event, not one a frame. */
        if(c->power!=PWR_RUN) can_key_clear(c);
    } else {
        if(c->can_reverse && age(c,c->can_rev_at)>=5000u) c->can_reverse=false;
        if(c->can_handbrake_valid && age(c,c->can_hb_at)>=5000u) { c->can_handbrake_valid=false; c->can_handbrake=false; }
        if((c->can_night || c->can_door_driver || c->can_pdc_level) && age(c,c->can_sig_at)>=5000u) {
            c->can_night=false; c->can_door_driver=false; c->can_pdc_level=0;
        }
    }
    /* Fallback auto-ACK timer. */
    if(c->out.sleep) c->bus_ack_due=false;       /* From a frame that arrived while the port was closing. */
    if(FEATURE_CAN && c->bus_ack_due && (int32_t)(c->now-c->bus_ack_at)>=0) {
        c->bus_ack_due=false;
        bus_send_raw(c,&bus_ack_byte,1,false);
        count(&c->bus_auto_acks);
    }
    /* Stuck CAN SWC key guard: latch after timeout so held keys do not re-trigger until released. */
    if((can_cfg(c)->flags&CAN_FLAG_STUCK_KEY) && c->can_swc_key!=NONE && !c->can_swc_latched) {
        uint32_t lim=can_cfg(c)->stuck_key_ds ? (uint32_t)can_cfg(c)->stuck_key_ds*100u : 5000u;
        if(age(c,c->can_swc_at)>=lim) c->can_swc_latched=true;
    }
    /* Liveness watchdog when ACC ON and CAN-box goes silent. Silence before that does not count. */
    if(!c->acc || c->power!=PWR_RUN) c->bus_quiet_at=c->now;
    else if(can_cfg(c)->silent_s && c->bus_ever_rx) {
        if(!c->bus_lost && age(c,c->bus_quiet_at)>=(uint32_t)can_cfg(c)->silent_s*1000u) {
            c->bus_lost=true;
            log_event(c,EVT_BUS_LOST,can_cfg(c)->silent_s);
            if((can_cfg(c)->flags&CAN_FLAG_LIVENESS_REINIT) && age(c,c->bus_reinit_at)>=5000u) {
                c->bus_reinit_at=c->now;
                bus_send_raw(c,bus_init_2e,sizeof bus_init_2e,false);
            }
        }
    }
    /* Boot-time PDC buzzer fallback while Android is not ready yet. */
    if(FEATURE_CAN_PDC && FEATURE_CAN_RULES && (can_cfg(c)->flags&CAN_FLAG_PDC_BEEP) && !c->ready && c->power==PWR_RUN &&
       (c->reverse || c->can_reverse) && c->can_pdc_level) {
        uint32_t cadence=c->can_pdc_level>=4 ? 150u : c->can_pdc_level==3 ? 300u : c->can_pdc_level==2 ? 500u : 800u;
        if(age(c,c->can_pdc_at)>=cadence) { c->can_pdc_at=c->now; beep(c); }
    }
    /* F5 09 hardware loopback self-test timeout (50 ms). */
    if(FEATURE_CAN && FEATURE_CAN_LOOPBACK && c->bus_lb_active && age(c,c->bus_lb_at)>=50u) {
        c->bus_lb_active=false;
        send2(c,0xF5,9,1);
    }
    /* Auto-baud probe state machine: locks only on CRC-verified frames with 0 new FE. */
    if(FEATURE_CAN && FEATURE_CAN_AUTOBAUD && c->bus_probe_state==1 && !c->baud_hold) {
        if(c->bus_valid_frames>c->bus_probe_valid0 && c->health.bus_fe==c->bus_probe_fe0) {
            bus_probe_stop(c,2);
        } else {
            if(!c->bus_probe_queried && age(c,c->bus_probe_at)>=150u && c->bus_valid_frames==c->bus_probe_valid0) {
                c->bus_probe_queried=true;
                bus_send_raw(c,bus_init_2e,sizeof bus_init_2e,false);
            }
            if(age(c,c->bus_probe_at)>=400u) {
                ++c->bus_probe_idx;
                if(c->bus_probe_idx>=sizeof probe_bauds_1200) {
                    bus_probe_stop(c,3);
                } else bus_probe_next(c);
            }
        }
    }
}

/* -- Amplifier -------------------------------------------------------- */
void amp_drive(Core *c, bool on, uint8_t why) {
    c->amp_off_until=0; c->amp_off_host=false;
    if((c->out.amp==PIN_HIGH)==on) return;
    c->out.amp=on ? PIN_HIGH : PIN_LOW;
    if(on) {
        c->amp_on_at=c->now; c->warm=true;
#if OPENFYT_AMP_CYCLE_MAX > 0
        audio_amp_cycle_edge(c);
#endif
    }
    else c->amp_off_at=c->now ? c->now : UINT32_MAX;
    if(!on && !c->booted && !c->audio.amp_starts) return;
    log_event(c,EVT_AMP,on ? AMP_ON : why);
}
/* How long the amplifier outlives the sound when power is about to go. */
uint32_t amp_hold(const Core *c, uint32_t least) {
    uint32_t lead=(uint32_t)c->set.policy.mute_lead_ds*100u, off=(uint32_t)c->set.policy.amp_off_ds*100u;
    if(off>lead) lead=off;
    return lead>least ? lead : least;
}
/* The shared gate before PB13 may go high, also used by audio_amp_state(). */
bool core_amp_start_allowed(const Core *c) { return audio_amp_start_allowed(c); }
/* Single ordered funnel for rest() and ask_suspend(): mute PB6 before taking PB13 down,
 * and cancel any mute-lead hold once the power state has already left RUN. */
void core_amp_off_hold(Core *c) {
    c->amp_fault=false;
    amp_off(c);
    c->amp_off_until=0; c->amp_off_host=false;
    c->out.unmute=PIN_LOW;
    if(c->out.amp!=PIN_RELEASED) amp_drive(c,false,AMP_POWER);
}

/* -- Outputs ---------------------------------------------------------- */
static bool is_night(const Core *c) {
    return c->illumination_filter.stable || c->light_filter.stable || c->can_night ||
           (c->veh_host_flags&VEH_NIGHT) || (c->rtc_set && in_window(c));
}
static bool in_window(const Core *c) {
    /* Hour and minute as one number. They only need to compare in the right order. */
    unsigned now=(unsigned)c->rtc[3]<<8|c->rtc[4];
    unsigned start=(unsigned)c->set.window[0]<<8|c->set.window[1];
    unsigned end=(unsigned)c->set.window[2]<<8|c->set.window[3];
    if(start==end) return false;
    return start<end ? (now>=start && now<end) : (now>=start || now<end);
}
CLANG_INLINE static bool running_until(const Core *c, uint32_t *until) {
    if(*until && (int32_t)(c->now-*until)>=0) *until=0;
    return *until!=0;
}
APART static void ready_prompt(Core *c) { ev0(c,1); ev0(c,1); core_prompt(c); }
/* The panel is lit before the host answers. The scans lost in stock's delay leave the
 * indicator report at a fixed distance from the one-second report. */
APART static void panel_acquired(Core *c) {
    uint8_t *timer=&c->ind.report_timer;
    if(c->wait==T_SUPPLY_CUT) ++*timer;
    else if(c->wait==T_SUPPLY_COLD+10) {
        uint32_t gone=age(c,c->second_at);
        *timer=(uint8_t)(c->second_due ? 10 : gone<180u ? 0 : (gone-180u)/100u);
    }
}
APART static void outputs(Core *c, bool t100) {
    const Policy *pol=&c->set.policy;
    Outputs *out=&c->out;
    bool on=audio_up(c);
    if(c->amp_off_at && !audio_amp_resting(c)) c->amp_off_at=0;
    if(c->power==PWR_RUN) {
        bool rev_eff=audio_reverse(c);
        if(c->camera!=(rev_eff || c->cam_host)) {
            c->camera=!c->camera;
            /* Entry immediately reports the edge. The next 100 ms scan
             * repeats it before the panel notification (8D4A). */
            if(!c->camera) panel_refresh(c);
            c->camera_ticks=c->camera ? 0 : 3;
        }
        if(c->camera && t100) {
            if(c->cam_host || c->reverse) ev(c,0x23,3);
            if(c->camera_ticks==0) { panel_refresh(c); c->camera_ticks=1; }
        }
        /* PC14 starts high even in timed mode. Only a camera exit starts the cutoff. */
        if(!c->camera && c->camera_ticks && age(c,c->second_at)>=1000 && !--c->camera_ticks)
            c->camera_power_off=true;
        if(c->camera || (c->set.bits[1]&0x20)) c->camera_power_off=false;
        if(c->acc_pulse) { --c->acc_pulse; out->acc_out=PIN_LOW; }
        else if(PLATFORM_L6315 && !c->acc && !host_parked(c) && !power_rap_keep_on(c)) out->acc_out=PIN_LOW;
        else if((c->acc || host_parked(c)) && age(c,c->since)>=T_FIRST)
            out->acc_out=c->camera_power_off ? PIN_LOW : PIN_HIGH;
        out->camera=c->camera ? PIN_LOW : PIN_HIGH;
        bool crank_mute=c->crank_held;
        if(crank_mute && !c->crank_mute_logged) { c->crank_mute_logged=true; log_event(c,EVT_CRANK_MUTE,c->in.supply); }
        else if(!crank_mute) c->crank_mute_logged=false;
        /* Both automatic and saved requests start their single hold at the mute edge. */
        if(!on) amp_off(c);
        bool wish=c->amp_want || ((pol->flags&POLICY_AMP_ALWAYS_ON) && !c->amp_explicit_off
            && on && c->alive && c->amp_session && !c->amp_due);
#if OPENFYT_DSP_GATE
        if(!on || !dsp_ready(c) || age(c,c->dsp_seen)>=2000u) c->dsp_state=0;
        dsp_route_changed(c);
        if(c->dsp_state==1 && age(c,c->dsp_settle)>=OPENFYT_DSP_ROUTE_GRACE_MS) c->dsp_state=0;
        /* Keep an already running amplifier warm through a mux change. Never
         * start a stopped amplifier before the new route is committed. */
        if(!c->dsp_state || (c->dsp_state==1 && out->amp!=PIN_HIGH)) wish=false;
        if(!wish || out->amp==PIN_HIGH) c->dsp_preamp=c->now;
#endif
        if(c->in.supply_failed) wish=false;
        /* It starts only with the unit up, and not too soon after it stopped. */
#if OPENFYT_AMP_CYCLE_MAX > 0
        audio_amp_cycle_gate(c,wish);
#endif
        if(out->amp!=PIN_HIGH && !core_amp_start_allowed(c)) wish=false;
        if(wish) amp_drive(c,true,0);
        else if(out->amp==PIN_HIGH) {
            bool lost=((!c->acc || c->low) && !c->reboot && !c->soft && !c->soft_at) || c->in.supply_failed;
            uint32_t hold=on ? (c->in.supply_failed ? amp_hold(c,0) : pol->amp_off_ds*100u) :
                amp_hold(c,lost ? T_AMP_OFF : 0);
#if OPENFYT_DSP_GATE
            if(hold<150) hold=150;
#endif
            /* A stop the host asked for must not cut short the lead that a shutdown needs. */
            if(!on && c->amp_off_host) {
                c->amp_off_host=false;
                if(hold && (int32_t)(c->now+hold-c->amp_off_until)>0) c->amp_off_until=(c->now+hold)|1u;
            }
            if(!c->amp_off_until && hold) { c->amp_off_until=(c->now+hold)|1u; c->amp_off_host=on; }
            else if(!c->amp_off_until || (int32_t)(c->now-c->amp_off_until)>=0)
                amp_drive(c,false,on && !c->in.supply_failed ? AMP_HOST : AMP_POWER);
        }
        bool rev_mute=(pol->flags&POLICY_REV_MUTE) && rev_eff;
        /* The mute in reverse can outlast it a little. */
        if(rev_mute && c->set.audio.reverse_lag_ds) c->reverse_until=(c->now+c->set.audio.reverse_lag_ds*100u)|1u;
        bool rev_lag=running_until(c,&c->reverse_until) && !rev_mute;
        bool source_mute=running_until(c,&c->source_until);
        uint8_t more=0, reason=0;
        if(source_mute) more|=MORE_SOURCE;
        if(rev_lag) more|=MORE_REVERSE_LAG;
        c->mute_more=more;
        if(c->muted || c->user_muted) reason|=1;
        if(running_until(c,&c->temp_mute_until)) reason|=2;
        if(crank_mute) reason|=4;
        if(rev_mute || rev_lag) reason|=8;
        if(pol->amp_on_ds && out->amp==PIN_HIGH && age(c,c->amp_on_at)<(uint32_t)pol->amp_on_ds*100u) reason|=16;
        if(c->amp_off_until) reason|=32;
        if(!on || !c->alive || c->in.supply_failed || c->amp_fault) reason|=64;
        if(c->lagging) {
            uint32_t t_unmute=pol->unmute_lag_ds ? (uint32_t)pol->unmute_lag_ds*100u : T_UNMUTE;
            c->lagging=age(c,c->mute_at)<t_unmute;
        }
        if(c->lagging || source_mute) reason|=128;
#if OPENFYT_DSP_GATE
        if(c->dsp_state!=2 || age(c,c->dsp_settle)<100 ||
           (out->amp==PIN_HIGH && age(c,c->amp_on_at)<300) ||
           (out->amp!=PIN_HIGH && (c->amp_want || c->amp_due))) { reason|=16; more|=MORE_DSP; }
#endif
        c->mute_reason=reason;
        Pin sound=c->mute_reason==0 ? PIN_HIGH : PIN_LOW;
        if(sound!=out->unmute) { out->unmute=sound; log_event(c,EVT_MUTE,c->mute_reason); }
        if(c->radio_at && age(c,c->radio_at)>=T_RADIO) {
            c->radio_at=0;
            if(c->source!=7) event(c,0xA1,2,0x5A);
            else if(c->dvd_playing) { c->dvd_paused=true; event(c,0xA1,2,0x24); }
        }
        if(!on) { c->idle_at=0; c->e4_idle=0; } /* Until the host asks for the state again. */
        if(c->e4_idle && c->idle_at && (int32_t)(c->now-c->idle_at)>=0) {
            event(c,0xA1,0x50,5);
            if(--c->e4_idle) c->idle_at=(c->now+T_IDLE_NEXT)|1u;
            else c->idle_at=0;
        }
        update_thermal_fan(c);
        /* It also stays lit until a shutdown the host asked for completes, and during active RAP. */
        bool lit=(c->acc || power_rap_keep_on(c)) && !c->low && (!c->soft || ((c->panel_keep || panel_fixed(c)) && c->panel_on));
        /* Night Panel darkens the panel, but reverse camera safety takes precedence. */
        bool show=lit &&
            (!c->notice_at || c->panel_keep || panel_fixed(c)) &&
            (!c->night_dark || c->camera) &&
            (c->ready ? c->panel_host : !c->reverse || panel_fixed(c));
        /* The panel goes off a little after the ignition, even if the ignition returns meanwhile. */
        bool ending=c->panel_ending && !c->reverse && !c->soft && (!c->low || c->panel_low) && !c->reboot && !c->soft_at;
        if(ending) {
            /* L6315 drops PC13 500 ms after PC14. Keep the supply fault delay separate. */
            show=age(c,c->panel_end)<(PLATFORM_L6315 && !c->panel_low ? 500 : T_PANEL_OFF);
        }
        if(!show) c->panel_at=c->now;
        bool panel_on=show && (c->panel_on || (c->ready && c->panel_host) || age(c,c->panel_at)>=c->panel_wait);
        if(panel_on!=c->panel_on) {
            c->panel_on=panel_on;
            if(!panel_on) {
                c->panel_ending=false;
                if(c->acc_deferred) {
                    c->acc_deferred=false;
                    acc_event(c,c->in.acc);
                    off_report(c);
                }
            }
            if(!c->ready) {
                if(panel_on) {
                    ready_prompt(c);
                    if(!c->greeted) { first_report(c); }
                    else panel_acquired(c);
                    antenna(c,true);
                }
                /* The initial panel snapshot includes an immediate camera status. */
                if(!c->greeted) { camera_edge(c); repeat_release(c); }
            }
        }
        out->panel=panel_on ? PIN_HIGH : PIN_LOW;
        if(c->paused && panel_on && !c->panel_ending && on && age(c,c->since)>=c->panel_wait) {
            c->paused=false;
            if(c->standby) ev0(c,0x10); else if(!c->source) { idle_reply(c); idle_reply(c); }
        }
    }
    /* At the first sign that power is going, before the filters agree, unless retained power will keep the sound. */
    if(((!c->in.acc || c->acc_hold_mute) && !power_rap_applies(c)) || power_dipped(c) || c->soft) { silence(c,QUIET_POWER); c->dipped=true; }
    /* A dip too short to count as a loss of power must not leave the sound off. */
    else if(c->silent && c->dipped && c->ready && !c->sound_due && !c->host_silent && !c->muted) { c->quiet_why=QUIET_DIP; sound(c,T_SOUND_BACK-c->acc_back_ms); }
    if(c->sound_due && c->gate && !c->host_silent && !c->mute_timer && !c->soft_at && !c->reboot &&
       (int32_t)(c->now-c->sound_at)>=0) {
        c->silent=c->sound_due=c->dipped=false; c->mute_armed=false;
    }
    if(c->amp_due && age(c,c->amp_at)>=audio_amp_delay(c)) { c->amp_due=false; c->amp_want=line(c,LINE_AMP); }
    /* The pin serves the debug port until then. Asleep it rests low, as in the original. */
    /* Observed: it does not start while the panel is going off. */
    if(c->lost_at && (int32_t)(c->now-c->lost_at)>=T_PANEL_OFF) {
        c->lost_at=0;
        c->gate=false;
        (void)play_pause(c);
    }
    bool first=out->mute==PIN_RELEASED &&
        c->now>=T_MUTE_PIN+(!c->acc && c->soft ? T_AMP_OFF : 0u) &&
        c->power==PWR_RUN && !panel_delay(c) &&
        (c->cycles || age(c,c->since)>=T_PANEL_AGAIN);
    /* Stock takes PA13 over at 10 s and holds it high until a later lift arms the release path. */
    if(first) {
        if(!c->host_silent && (c->quiet_why==QUIET_NONE || c->quiet_why==QUIET_POWER ||
                              c->quiet_why==QUIET_START)) c->quiet_why=QUIET_START;
        c->silent=true;
    }
    if(first || out->mute!=PIN_RELEASED)
        out->mute=c->silent && !out->sleep ? PIN_HIGH : PIN_LOW;
    /* PF0 and PF1 select the panel's AVDD supply and PB4 its VCOM voltage. Only 0B 05 and 0B 03 may change them. */
    if(!out->sleep) {
        out->avdd0=c->set.avdd&1 ? PIN_HIGH : PIN_LOW;
        out->avdd1=c->set.avdd&2 ? PIN_HIGH : PIN_LOW;
    }
    out->vcom=c->set.vcom;
    if(FEATURE_CAN && FEATURE_CAN_AUTOBAUD && c->bus_probe_state==1) out->baud=c->bus_probe_baud;
    else if(c->baud_hold && c->baud_q_tail!=c->baud_q_head) out->baud=c->baud_next[c->baud_q_tail];
    else out->baud=c->bus_baud;
    out->bus_uart_mode=can_cfg(c)->uart_mode;
    out->bus_pa14_low_sleep=(can_cfg(c)->flags&CAN_FLAG_PA14_LOW_SLEEP)!=0;
    out->bus_wake_exti=(can_cfg(c)->flags&CAN_FLAG_WAKE_EXTI)!=0;
    if(!out->infrared && c->ir_tail!=c->ir_head) {
#if OPENFYT_TV_IR
        if((uint16_t)c->ir_q[c->ir_tail]!=0x8057 || ++c->tv_ir_delay==200)
#endif
        {
#if OPENFYT_TV_IR
            c->tv_ir_delay=0;
#endif
            out->infrared=c->ir_q[c->ir_tail];
            c->ir_tail=(uint8_t)((c->ir_tail+1u)&3u);
        }
    }
    if(FEATURE_TOUCH_IR && !out->infrared && c->ir_tail==c->ir_head && c->touch_ir && !c->touch_delay) {
        out->infrared=c->touch_ir; c->touch_ir=0;
    }
}
/* Cross-fade shown on the button lights until the host takes over. Red, green and blue each
 * rise, fall or hold in one of four phases. The first pass keeps green dark. */
static void color(Core *c) {
    enum { UP, DOWN, LOW, HIGH, STEPS=123 };
    static const uint8_t phases[5][3]={
        {UP,LOW,UP}, {DOWN,DOWN,HIGH}, {UP,LOW,DOWN}, {DOWN,UP,LOW}, {UP,HIGH,UP}};
    if(!c->panel_on) { c->out.color[0]=c->out.color[1]=c->out.color[2]=0; return; }
    if(c->power!=PWR_RUN) return;
    if(c->set.policy.rgb[0]!=NONE && c->set.policy.rgb[1]!=NONE && c->set.policy.rgb[2]!=NONE) {
        uint8_t dim=c->set.policy.rgb_night_pct && c->set.policy.rgb_night_pct<100 && is_night(c)
            ? c->set.policy.rgb_night_pct : 100;
        for(unsigned i=0;i<3;++i)
            c->out.color[i]=dim==100 ? c->set.policy.rgb[i] : (uint8_t)((uint32_t)c->set.policy.rgb[i]*dim/100u);
        return;
    }
    if(!FEATURE_RGB_EFFECTS) {
        for(unsigned i=0;i<3;++i) c->out.color[i]=128;
        return;
    }
    if(age(c,c->color_at)>=T_COLOR) {
        c->color_at=c->now;
        if(++c->color_step>=STEPS) { c->color_step=0; c->color_phase=c->color_phase%4+1; }
    }
    uint8_t step2=(uint8_t)(2u*c->color_step);
    const uint8_t level[4]={(uint8_t)(4u+step2),(uint8_t)(254u-step2),8,250};
    for(unsigned i=0;i<3;++i) c->out.color[i]=level[phases[c->color_phase][i]];
    if(!c->color_phase) c->out.color[1]=0;
}
/* The time of day, counted in every power state. */
static void clock_tick(Core *c) {
    if(++c->rtc_ms<1000) return;
    c->rtc_ms=0;
    if(++c->rtc[5]<60) return;
    c->rtc[5]=0;
    if(c->parked_min<0xFFFFu) ++c->parked_min;
    if(++c->rtc[4]>=60) { c->rtc[4]=0; if(++c->rtc[3]>=24) c->rtc[3]=0; }
}
/* Two thresholds, so that noise at one level cannot make the night settings flicker. */
static void headlight(Core *c) {
    uint8_t dark=c->in.light<LIGHT_NIGHT ? 1 : c->in.light>LIGHT_DAY ? 0 : c->light_filter.stable;
    (void)settle(&c->light_filter,dark,T_LIGHT);
}
/* Hold monotonic start times short of the signed half-range so a 49.7-day
 * wrap cannot invert long-idle tests. */
STOCK_GCC_INLINE(APART static) void hold_ages(Core *c) {
    /* Sorted word deltas: a byte per field instead of a halfword absolute offset. */
    /* DSP and cycling change the layout. Derive every step from this build. */
#define STEP(a,b) ((offsetof(Core,b)-offsetof(Core,a))/sizeof(uint32_t))
    static const uint8_t age_steps[]={
        STEP(now,since),
        STEP(since,off_since),
        STEP(off_since,panel_at),
        STEP(panel_at,alive_since),
        STEP(alive_since,amp_on_at),
        STEP(amp_on_at,amp_off_at),
        STEP(amp_off_at,learn_at),
        STEP(learn_at,low_since),
        STEP(low_since,ok_since),
        STEP(ok_since,mute_at),
        STEP(mute_at,amp_at),
        STEP(amp_at,bus_at),
        STEP(bus_at,bus_last),
        STEP(bus_last,bus_last_valid),
        STEP(bus_last_valid,reverse_since),
        STEP(reverse_since,heartbeat_at),
        STEP(heartbeat_at,color_at),
        STEP(color_at,crank_at),
        STEP(crank_at,bus_reinit_at),
        STEP(bus_reinit_at,veh_host_at),
        STEP(veh_host_at,can_swc_at),
        STEP(can_swc_at,can_pdc_at),
        STEP(can_pdc_at,can_rev_at),
        STEP(can_rev_at,can_hb_at),
        STEP(can_hb_at,can_sig_at),
        STEP(can_sig_at,temp_at),
        STEP(temp_at,last_key_at),
        STEP(last_key_at,low_at),
        STEP(low_at,saved_at),
        STEP(saved_at,pm.run_start_at),
        STEP(pm.run_start_at,pm.trend_at),
        STEP(pm.trend_at,pm.crank_win_at),
        STEP(pm.crank_win_at,pm.wake_win_at),
        STEP(pm.wake_win_at,pm.cal_arm_at),
        STEP(pm.cal_arm_at,audio.muted_at),
    };
#undef STEP
    uint8_t *base=(uint8_t *)c;
    unsigned offset=0;
    for(unsigned i=0;i<sizeof age_steps;++i) {
        offset+=(unsigned)age_steps[i]*4u;
        uint32_t *t=(uint32_t *)(void *)(base+offset);
        if(age(c,*t)>0x40000000u) *t=c->now-0x40000000u;
    }
}
static void repeat_release(Core *c) {
    if(c->reverse_left) { --c->reverse_left; ev(c,0x23,2); }
}
APART void report_levels(Core *c) { ev(c,5,0xF2); ev(c,0xD1,c->in.supply); ev(c,0xD2,c->in.light); }
APART static void every_second(Core *c) {
    if(c->host_hold_s) --c->host_hold_s;
    if(FEATURE_GM_TELEMETRY && c->gm_telemetry>=9 && (!stock_ready(c) || age(c,c->gm_beat_at)>1800u)) stop_stock(c);
    /* Restore the stock indicator/ACC ordering without emitting a second indicator.
       A periodic confirmation requires a heartbeat since the last tick. */
    if(FEATURE_GM_TELEMETRY && c->gm_telemetry==11) {
        stock_indicator(c);
        c->gm_telemetry=10;
    }
    if(c->b91) --c->b91;
    /* The 7E hold keeps 31 but reports supply. Start-stop holds
     * 31 on the loss tick. Later reports use the ignition input. */
    bool acc=c->in.acc;
    bool ending=panel_delay(c);
    if(!acc || (c->acc_held && !c->acc_back_ms)) {
        ev(c,0xD1,c->in.supply);
        if(!acc) ev0(c,0x22);
    } else if(!c->gate) send3(c,0x0A,c->set.mask,0,0);
    if((c->set.bits[1]&8) && c->lost_at) {
        if(!ending) acc=true;
        else if(!acc && c->panel_ending) { c->acc_deferred=true; return; }
    }
    /* Start-stop reports the ignition as on once more, in the second that confirms the loss. */
    uint32_t held_limit=(uint32_t)c->set.threshold[0]*256u+c->set.threshold[1];
    if((c->set.bits[1]&8) && c->loss_ticks==held_limit+1u && !c->acc_back_ms) acc=true;
    acc_event(c,acc);
    /* Camera release repeats share the indicator scan. On a second boundary
     * stock sends the repeat after ACC and before the rotating reports. */
    repeat_release(c);
    /* A brake change since the last second is reported here and restarts the rotation (89D8). */
    const Debounce *brake=&c->brake_filter;
    if(brake->age<900u && (brake->age>=T_BRAKE || brake->raw!=brake->stable)) { brake_report(c); c->seconds=0; }
    /* Stop rotating the host reports while the host is down (88D8).
     * On the first active sample the brake precedes the ready prompt. */
    if(ending || c->soft || (!c->panel_on && !c->ready && !c->lost_at)) {
        if(acc || age(c,c->off_since)<T_OFF_NOTICE) off_report(c);
        return;
    }
    uint8_t slot=c->seconds;
    if(++c->seconds>=3) c->seconds=0;
    if(!c->lost_at) {
        if(!slot && !c->greeted && c->now-c->since==1000u) brake_report(c);
        if(!c->acc || c->low || c->soft) off_report(c);
        else if(c->gate ? !slot : c->panel_on) { ev0(c,1); if(!c->gate) core_prompt(c); }
    }
    if(slot>1) brake_report(c);
    else if(slot) report_levels(c);
}
static void input_changes(Core *c) {
    const Policy *pol=&c->set.policy;
    if(c->now>=3000u) c->started_long=true;
    if((pol->flags&POLICY_HW_RECOVERY) && !c->started_long) {
        if(c->in.panel[0]<0x40 && c->in.panel[1]<0x40) {
            if(!c->chord_since) c->chord_since=c->now;
            else if(age(c,c->chord_since)>=1500u) { log_event(c,EVT_BOOTLOADER,1); c->out.bootloader=true; }
        } else c->chord_since=0;
    }
    if(!c->resting) (void)settle(&c->illumination_filter,c->in.illumination,c->in.illumination ? 5 : 900);
    if(c->power==PWR_RUN && c->acc && !c->low && (c->ready || !c->panel_keep) && !panel_fixed(c) &&
       (c->panel_due || panel_request(c)!=c->panel_wish)) panel_refresh(c);
    /* A loss counts from the first one-second tick after it, or after the 7E delay, but never within 0.5 s. */
    uint16_t acc_need=c->in.acc ? T_ACC : c->acc_held ? UINT16_MAX : c->loss_ticks>1 ? 1 : T_ACC_LOST;
    if(!(c->set.threshold[0]|c->set.threshold[1]) &&
       (c->set.bits[1]&8) && !c->in.acc) acc_need=800;
    /* L6315 uses a fixed loss interval independent of the second tick.
     * ignition_line already holds the input for a configured 7E delay. */
    if(PLATFORM_L6315 && !c->in.acc) acc_need=600;
    if(settle(&c->acc_filter,c->in.acc,acc_need)) {
        uint32_t gone=age(c,c->off_since);
        bool brief=c->acc_filter.stable && gone<T_PANEL_OFF;
        c->acc=c->acc_filter.stable;
        c->alive_since=c->off_since=c->panel_at=c->now;
        c->cycles=0; c->panel_wait=T_PANEL_AGAIN;
        /* A dark panel first sits out the time the ignition should have been off. */
        if(brief && !c->panel_ending) c->panel_wait=(uint16_t)(T_PANEL_AGAIN+T_PANEL_OFF-gone);
        if(c->acc) {
            c->soft=false; c->soft_at=c->notice_at=0;
            /* power_on_acc restores the normal RAP deadline below. */
            log_event(c,EVT_ACC_ON,0);
        }
        else {
            log_event(c,EVT_ACC_OFF,0); can_edges_clear(c);
            if(!power_rap_keep_on(c)) {
                if(c->panel_on && !c->panel_ending) { c->panel_ending=true; c->panel_low=false; c->panel_end=c->now; }
                power_clear_ready(c); c->heartbeat=NONE;
            }
        }
        power_on_acc(c);
        if(!c->acc && c->acc_off_min) {
            uint16_t sec=(uint16_t)(c->acc_off_min*60u);
            if(sec) power_set_off_limit(c,(uint32_t)sec*1000u-(sec>2 ? 2000u : 0u),SHUT_ACC_TIMEOUT);
            c->acc_off_min=0;
        }
        /* A door that was already open when the ignition dropped (or whose rising edge
         * arrived during the ACC debounce) must still shorten the retained-power deadline. */
        if(!c->acc) power_door_at_acc_loss(c);
        /* ACC is published by the periodic report, not a second time on debounce. */
        if(!c->acc) {
            /* Before debug handoff stock permits early PB6 return only
             * when the loss was confirmed on the host report tick. */
            c->host_back=c->out.mute!=PIN_RELEASED || age(c,c->second_at)>=1000;
            if(!power_rap_keep_on(c)) {
                c->lost_at=c->now|1u;
                if((!(c->set.bits[1]&8) ||
                    (c->set.threshold[0]|c->set.threshold[1])))
                    ++c->ind.report_timer;
                drop_user_mute(c);
            }
        } else if(c->alive) {
            c->muted=c->resuming=true;
            c->host_back=brief && c->host_back;
        }
    }
    /* Asleep with nothing changing, the four non-critical filters stay untouched; ACC and supply stay live. */
    if(!c->resting) {
        if(settle(&c->reverse_filter,c->in.reverse && !(c->set.bits[0]&1),T_REVERSE)) {
            c->reverse=c->reverse_filter.stable;
            if(c->reverse!=c->reverse_shown) { c->reverse_due=true; c->reverse_since=c->now; }
            if(c->power==PWR_RUN) camera_edge(c);
            sound(c,T_SOUND_REVERSE);
            /* The user's mute gives way to parking tones and returns afterwards. */
            if(c->reverse && c->user_muted && !(pol->flags&POLICY_REV_MUTE)) {
                user_mute(c,false); c->mute_kept=true; ev0(c,3);
            } else if(!c->reverse && c->mute_kept) {
                user_mute(c,true); if(c->power==PWR_RUN) ev0(c,2);
            }
        }
        /* Reports whatever holds once the delay is over, even if that is what the host was last told. */
        if(c->reverse_due && age(c,c->reverse_since)>=T_REVERSE_SHOWN) {
            c->reverse_due=false; c->reverse_shown=c->reverse;
            if(c->power==PWR_RUN) { if(!c->reverse && c->standby) ev0(c,0x10); else ev(c,4,c->reverse ? 6 : c->source); }
        }
        Debounce *brake=&c->brake_filter;
        bool brake_changed=settle(brake,c->in.handbrake,T_BRAKE);
        if(brake_changed) c->handbrake=brake->stable;
        else if(brake->age>=T_BRAKE && brake->age<900u) ++brake->age;
        if(c->power==PWR_RUN && brake->age==900u) {
            bool report=age(c,c->alive_since)>=1100u;
            ++brake->age;
            if(report) brake_report(c);
        }
    }
    power_supply(c);
    if(c->soft_at && age(c,c->soft_at)>=T_SHUTDOWN) {
        c->soft=true; c->soft_at=0; power_clear_ready(c);
        shutdown_panel(c);
        c->notice_at=(c->now+play_pause(c))|1u;
    }
    if(!c->reboot && c->notice_at && (int32_t)(c->now-c->notice_at)>=0) { c->notice_at=0; shutdown_notice(c); }
}
bool core_can_save(const Core *c) {
    return !c->low && !c->pm.adc_fault && !c->in.supply_failed &&
           c->pm.adc_filt>=power_eff_low_on(c) && (c->now-c->supply_at)<=10u;
}
#if OPENFYT_HOST_READY_LIMIT_MS
static uint32_t not_ready_at, not_ready_prompt_at;
static void not_ready_watch(Core *c) {
    if(c->power!=PWR_RUN || !c->acc || c->ready || !c->alive) { not_ready_at=not_ready_prompt_at=0; return; }
    if(!not_ready_at) { not_ready_at=c->now; return; }
    if(age(c,not_ready_at)<OPENFYT_HOST_READY_LIMIT_MS) return;
    if(!not_ready_prompt_at || age(c,not_ready_prompt_at)>=OPENFYT_HOST_READY_PROMPT_MS) {
        not_ready_prompt_at=c->now;
        core_prompt(c);
        log_event(c,EVT_HOST_RESTART,3);
    }
}
#endif
void core_init(Core *c, const Settings *settings, const char *version) {
    if(!settings) settings_default(&c->set);
    else if(settings!=&c->set) c->set=*settings;
    core_init_loaded(c,version);
}
/* Boot has already loaded the settings directly into Core. Keep the
 * standalone caller's large copy out of the flash image. */
APART void core_init_loaded(Core *c, const char *version) {
    uint8_t *raw=(uint8_t *)c;
    memset(raw,0,offsetof(Core,set));
    memset(raw+offsetof(Core,set)+sizeof c->set,0,sizeof *c-offsetof(Core,set)-sizeof c->set);
    if(!settings_valid(&c->set)) settings_default(&c->set);
    build_version=version; c->source=SOURCE_NONE;
    c->health.bus_tx_on=true;
    c->panel_keep=(c->set.lines&LINE_PANEL)!=0;
    c->beep_off=((c->set.lines&LINE_BEEP_OFF)!=0) ||
        ((c->set.audio.flags&AUDIO_KEEP_BEEP) && (c->set.audio.flags&AUDIO_BEEP_IS_OFF));
    c->bus_baud=baud_of(c->set.baud);              /* F5 auto-baud persists; stock 0x67 remains RAM-only. */
#if OPENFYT_TV_IR
    c->tv_c89=3;
#endif
    c->audio.supply_min=c->audio.supply_amp=NONE;
    c->heartbeat=NONE;
    c->panel_pending=c->panel_down=c->press.key=c->last_key=c->can_swc_key=NONE;
    c->steer_filter.raw=c->steer_filter.stable=NONE;
    for(unsigned r=0;r<PANEL_ROWS;++r) c->panel_filter[r].raw=c->panel_filter[r].stable=NONE;
    c->out.fan=PLATFORM_L6315 ? PIN_LOW : PIN_HIGH; c->out.mute=PIN_RELEASED; c->fan_auto=true;
    bus_update_flags(c);
    power_init(c);
}
/* Seconds since the ignition line dropped. PA13 mutes when the 7E delay has less than 4 s left, and a
 * line that returned counts on for a while. */
CLANG_NOINLINE static void ignition_line(Core *c) {
    uint32_t delay=c->set.threshold[0]*256u+c->set.threshold[1];
    bool second=age(c,c->second_at)>=1000;
    if(!c->in.acc) {
        if(!c->losing || c->acc_back_ms) { c->losing=true; c->loss_ticks=0; c->acc_back_ms=0; }
        else if(second) ++c->loss_ticks;
    } else if(!c->losing) c->acc_back_ms=0;
    else if(++c->acc_back_ms>T_LOSS_SEEN) c->losing=false;
    else if(second) ++c->loss_ticks;
    c->acc_held=c->losing && c->loss_ticks<=delay;
    bool hold=c->acc_held && delay;
    c->acc_hold_mute=hold && delay-c->loss_ticks<4;
    if(hold) c->in.acc=true;
}
static inline __attribute__((always_inline)) void periodic_reports(
    Core *c, Power before, bool t10, bool t100) {
    bool report_hold=host_report_hold(c);
    /* The clock always runs: the ignition delay counts on it. A held report stays due. */
    bool second=age(c,c->second_at)>=1000;
    if(second) c->second_due=true;
    bool due=c->second_due;
    /* Stock's default loss countdown replaces its last periodic group with
     * the suspend notice. Keep the actual cut and host handshake deadlines. */
    bool final_report=!c->acc && c->off_limit==T_ACC_OFF &&
        age(c,c->off_since)>=T_ACC_OFF-T_ACC_LOST;
    if(before==PWR_RUN && c->power==PWR_RUN && !final_report) {
        /* The stock 100 ms indicator scan shares the host second boundary.
         * The loss notice precedes the indicator, followed by supply and ACC. */
        uint32_t recovered=age(c,c->ok_since);
        bool resume_edge=c->paused && c->resuming && c->wait==T_KEY_WARM;
        bool loss_notice=c->ready &&
            (c->acc_back_ms==T_LOSS_SEEN || recovered==1000);
        if(loss_notice || (due && (resume_edge || (!report_hold &&
            (c->losing || c->lost_at || recovered<1000 || c->low ||
             (c->paused && c->alive && !c->panel_on && !c->soft))))))
            ev0(c,0x20);
        indicators(c,t10,t100,report_hold);
        if(t100 && !due) repeat_release(c);
    }
    /* Asleep nothing moves until the state changes, so most of the work is left out. Once a
     * second or so it is done all the same, for the times that run out meanwhile. */
    c->resting=c->out.sleep && c->power==before && (c->now&1023u);
    if(!c->resting) { outputs(c,t100); color(c); }
    if(c->power==PWR_RUN) {
        if(c->last_key!=NONE && age(c,c->last_key_at)>(uint32_t)c->set.policy.dblclick_ds*100u) flush_click(c);
        steering(c); panel_keys(c); knob(c);
    } else { c->click_pending=false; c->last_key=NONE; c->press=(Press){.key=NONE}; c->panel_down=NONE; }
#if OPENFYT_HOST_READY_LIMIT_MS
    not_ready_watch(c);
#endif
    /* The silent-host cut finishes its report before the supply goes low.
     * Key release sends one catch-up group without moving the next second. */
    if(second) c->second_at+=1000;
    if(!report_hold) c->second_due=false;
    if(c->power==PWR_RUN && !c->reboot && !c->soft_at && !final_report && !report_hold &&
       (due || (!PLATFORM_L6315 && c->cycles && before==PWR_HOST))) every_second(c);
}
void core_tick(Core *c, const Inputs *in) {
    c->in=*in; core_tick_sampled(c);
    if(!c->resting) audio_record(c);
}
/* The board samples straight into c->in, which saves a copy on every tick. */
void core_tick_sampled(Core *c) {
    if(!c->booted) {
        /* The board fills in the cause after core_init. */
        c->pm.last_wake_reason=c->health.reset_cause==2 ? WAKE_WATCHDOG : WAKE_POWER_ON;
        log_event(c,EVT_BOOT,c->health.reset_cause); c->booted=true;
    }
    ++c->now;
    if(++c->tick_ms>=100) c->tick_ms=0;
    bool t10=(c->tick_ms%10u)==0, t100=(c->tick_ms==c->ind.phase);
    if(FEATURE_TOUCH_IR && c->touch_delay) --c->touch_delay;
    /* Stock 25DC qualifies PA3 before the 2724 sleep loop. Counting
     * during qualification wakes a parked unit after only 25 seconds. */
    if(c->power==PWR_SLEEP && c->in.host_armed && t10) {
        if(c->in.light<114) ++c->sleep_lo;
        if(++c->sleep_r6%200u==0) {
            if(c->sleep_lo>100u) c->sleep_r6=0;
            c->sleep_lo=0;
        }
        if(c->sleep_r6>=2501u) { c->sleep_r6=0; c->in.host_wake=true; c->sleep_lo=0; }
    }
    if(c->power==PWR_SLEEP && c->parked_min>=4320u && c->out.supply!=PIN_LOW) {
        c->out.supply=c->out.host_power=c->out.power_key=PIN_LOW;
        c->pm.sleep_ms=UINT32_MAX; c->pm.sleep_end=SHUT_MAX_PARK;
    }
    if(t100 && c->mute_timer) {
        --c->mute_timer;
    }
    if(c->out.mute==PIN_HIGH && c->mute_armed && !c->mute_timer && !c->host_silent && !c->sound_due &&
       c->gate && c->power==PWR_RUN) {
        c->silent=false; c->mute_armed=false;
    }
    ignition_line(c);
    if(c->rx_length) {
        /* Stock holds a complete panel query until the next byte. Keep the
         * real arrival time for host liveness. Malformed queries still expire. */
        const uint8_t *r=c->rx;
        if(age(c,c->rx_at)>=T_FRAME && !(c->rx_length==6 && r[0]==0x88 && r[1]==0x55 &&
                r[2]==0 && r[3]==1 && r[4]==0xC5 && r[5]==(1^0xC5))) {
            /* Give up on an unfinished frame and resume at the next candidate header. */
            ++c->bad_frames;
            unsigned at=1, keep=c->rx_length;
            while(at<c->rx_length) {
                if(c->rx[at]==0x88 && (at+1u==c->rx_length || c->rx[at+1]==0x55)) { keep=at; break; }
                ++at;
            }
            if(keep>=c->rx_length) c->rx_length=0;
            else {
                c->rx_length=(uint16_t)(c->rx_length-keep);
                discard_prefix(c->rx,keep,c->rx_length);
                c->rx_at=c->now;
            }
        }
        /* Budgeted parse also drains bytes deferred by the per-call work ceiling. */
        parse(c);
    }
    if(c->power!=PWR_RUN) c->cam_evt=0;
    if(c->cam_evt && (int32_t)(c->now-c->cam_at)>=0) {
        c->cam_host=c->cam_evt==3;
        camera_edge(c);
        c->cam_evt=0;
    }
    clock_tick(c);
    if(!c->resting) headlight(c);
    input_changes(c);
    Power before=c->power;
    power_step(c);
    periodic_reports(c,before,t10,t100);
    bus_timeout(c);
    if(!c->resting) { bus_report(c); bus_service(c); }
    beep_tick(c);
    power_account(c);
    if(!(c->now&0xFFFFFu)) hold_ages(c);
    /* Save once edits stop, and before power can be removed. */
    c->out.save=false;
    /* Never write flash while the supply is failing. */
    /* Edits that keep coming are written at most every T_SAVE_GAP while driving, and so is a page that
     * keeps failing. With the ignition off or the host going down they are written at once. */
    bool parked=c->power!=PWR_RUN || (!c->acc && c->started_long);
    uint32_t retry= c->save_failures>SAVE_RETRIES ? T_SAVE_RETRY_SLOW :
        c->save_failures ? T_SAVE_RETRY : 0;
    bool retry_due=!retry || age(c,c->saved_at)>=retry;
    /* Ungated stock edits request persistence immediately. Board voltage,
     * audio-edge and flash wear protections still govern the actual write. */
    /* The gated countdown expires on the fifth one-second boundary after
     * the edit. Once due, keep it due across a delayed supply recovery. */
    uint32_t quiet=c->gate ? T_SAVE+1u+age(c,c->second_at) : 0;
    if(c->dirty && core_can_save(c) && retry_due &&
       (parked || c->out.bootloader || age(c,c->dirty_at)>=quiet ||
        age(c,c->saved_at)>=T_SAVE_RETRY)) {
        c->dirty=false; c->out.save=true; c->save_outstanding=true;
    }
}
