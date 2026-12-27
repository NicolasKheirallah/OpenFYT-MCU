#include "audio.h"
#include "power_mgr.h"
#include <stddef.h>

/* Kept out of the caller, whose stack would otherwise hold the buffers of all of them at once. */
#if defined(__GNUC__) || defined(__clang__)
#define APART __attribute__((noinline))
static inline void compiler_barrier(void) { __asm__ __volatile__("" ::: "memory"); }
#else
#define APART
static inline void compiler_barrier(void) {}
#endif

enum { NONE = 0xFF, IDLE = 0xFF };
/* Milliseconds. Values marked (observed) were measured by running the original
 * firmware as a black box in the machine model. */
enum {
    T_ACC = 20, T_ACC_LOST = 500, T_REVERSE = 5,
    T_REVERSE_SHOWN = 2500, T_BRAKE = 50, T_MUTE_PIN = 10055,
    T_SOUND = 3000, T_AMP_FREE = 4500, T_AMP_OFF = 90, T_SOUND_BACK = 3900, T_SOUND_REVERSE = 900,                                               /* observed */
    T_SUPPLY_COLD = 200, T_SUPPLY_CUT = 5000, T_HOST = 1000, T_KEY = 800,       /* observed */
    T_ALIVE = 7100, CYCLE_LIMIT = 10,                                           /* observed */
    T_ACC_OFF = 30000, T_OFF_SOON = 1400, T_ASK_LIMIT = 120000, T_REMIND = 3000,                    /* observed */
    T_CONFIRM_LIMIT = 125000, T_SUSPEND = 5100, T_SUSPEND_OFF = 100,            /* observed */
    T_DEEP_OFF = 11850, T_FIRST = 85, T_OFF_NOTICE = 3090,                                          /* observed */
    T_DEEP = 120000, T_KEY_COLD = 250, T_KEY_WARM = 2250, T_KEY_LOW = 300,      /* observed */
    T_UNMUTE = 900, T_TEMP_MUTE = 2900, T_TEMP_SOUND = 2050, T_PANEL = 880, T_PANEL_AGAIN = 1230, T_PANEL_OFF = 1100, T_SHUTDOWN = 1000, T_BEEP = 60,              /* observed */
    T_RADIO = 112, T_RADIO_MUTE = 1910,                      /* observed */
    T_IDLE_FIRST = 1314, T_IDLE_NEXT = 1000,                 /* observed */
    T_RADIO_NEXT = 910, T_LOW_LEAST = 1110, T_BEEP_AGAIN = 100, T_GLITCH = 5,    /* observed */
    T_CRANK_HOLD = 300,
    T_BEAT = 500, T_COLOR = 100,                                                /* observed */
    T_STEER = 30, T_PRESS = 40, T_PANEL_KEY = 25, T_LOW = 500, T_OK = 1200,
    T_SAVE = 2000, T_BUS_FLUSH = 6, T_SAVE_GAP = 10000, SAVE_RETRIES = 3, T_LIGHT = 100, LIGHT_NIGHT = 116, LIGHT_DAY = 140, BUS_BATCH = 21, BUS_BACKLOG = 128, BUS_TX_LIMIT = 896, T_FRAME = 100
};
static const char *build_version;
/* The adapter options in force: none in a build without them, whatever is stored. */
static const CanConfig *can_cfg(const Core *c) {
    static const CanConfig none;
    return FEATURE_CAN ? &c->set.can_cfg : &none;
}

static uint32_t age(const Core *c, uint32_t since) { return c->now - since; }
static void fill(uint8_t *to, uint8_t value, unsigned count) { while(count--) *to++=value; }
static uint8_t apart(uint8_t a, uint8_t b) { return a>b ? a-b : b-a; }

void policy_default(Policy *p) {
    *p=(Policy){.rgb={NONE,NONE,NONE}};
}
void can_config_default(CanConfig *cfg) {
    *cfg=(CanConfig){0};
}
void power_limits_default(PowerPolicy *p) {
    p->low_hyst_adc=p->low_shut_mv_lo=p->low_shut_mv_hi=p->low_rec_mv_lo=p->low_rec_mv_hi=0;
}
void settings_default(Settings *s) {
    static const uint8_t window[4]={19,0,7,0};
    *s=(Settings){.mask=0x40, .bits={0,0x20}, .backlight=50, .tuple={2,0,0,255}, .baud={0,0x96,0}};
    fill((uint8_t *)s->steering,NONE,sizeof s->steering);
    fill((uint8_t *)s->panel,NONE,sizeof s->panel);
    for(unsigned i=0;i<4;++i) s->window[i]=window[i];
    policy_default(&s->policy);
    can_config_default(&s->can_cfg);
}
static uint32_t baud_of(const uint8_t *b) { return (uint32_t)b[0]<<16|(uint32_t)b[1]<<8|b[2]; }
static bool baud_ok(uint32_t baud) { return baud>=1200 && baud<=921600; }
static bool policy_valid(const Policy *p) {
    if(p->night_floor>100 || p->rgb_night_pct>100) return false;
    if(p->fan_on_c && p->fan_off_c>p->fan_on_c) return false;
    uint8_t lo=p->low_off ? p->low_off : SUPPLY_LOW;
    uint8_t hi=p->low_on ? p->low_on : SUPPLY_OK;
    if(lo>=hi || p->low_off>SUPPLY_LOW_MAX || p->low_on>SUPPLY_OK_MAX || p->crank_ds>100 ||
       p->acc_grace_s>120 || p->fade_ms_10>50 || p->key_tol>100 || p->dblclick_ds>50 ||
       p->bus_sum>4 || p->fan_on_c>120 || p->fan_off_c>120 || p->overtemp_c>150) return false;
    if(p->flags & ~(POLICY_GAMMA|POLICY_CRANK_MUTE|POLICY_HW_RECOVERY|POLICY_BUS_CHECK|POLICY_AMP_ALWAYS_ON|POLICY_REV_MUTE|POLICY_DBL_DELAY)) return false;
    return p->amp_on_ds<=50 && p->amp_off_ds<=50 && p->temp_mute_ds<=100 && p->beep_ms_10<=50;
}
static bool macro_valid(const Macro *m) {
    if(!m->action) return true;
    return m->key<KEYS && m->trigger && m->trigger<=TRIGGER_DOUBLE && m->action<=MACRO_REMAP &&
        (m->action!=MACRO_REMAP || m->arg<KEYS) && (m->action!=MACRO_BACKLIGHT || m->arg<=100) &&
        (m->action!=MACRO_FAN || m->arg<=1);
}
static bool can_rule_valid(const CanRule *r) {
    if(!r->target) return true;
    return r->profile<=CAN_PROF_MAX && r->offset<16 && r->target<=CAN_SIG_PDC && r->flags<=3 &&
        (r->target!=CAN_SIG_SWC || r->arg<KEYS);
}
static bool can_head_valid(const CanConfig *cc) {
    return cc->profile<=CAN_PROF_MAX && cc->uart_mode<=CAN_UART_8N2 && cc->auto_ack_ms<=200 &&
        !(cc->flags & ~CAN_FLAGS_ALL) && cc->stuck_key_ds<=200;
}
bool settings_valid(const Settings *s) {
    if(s->backlight>100 || s->gain>3 || !baud_ok(baud_of(s->baud))) return false;
    if(s->window[0]>23 || s->window[2]>23 || s->window[1]>59 || s->window[3]>59) return false;
    for(unsigned i=0;i<KEYS;++i) if(s->mode[i]>6) return false;
    if(!policy_valid(&s->policy) || !audio_options_valid(&s->audio) ||
       !power_policy_valid(&s->power_cfg,&s->policy)) return false;
    if(FEATURE_MACROS) for(unsigned i=0;i<MACROS;++i) if(!macro_valid(&s->macros[i])) return false;
    if(!FEATURE_CAN) return true;
    if(!can_head_valid(&s->can_cfg)) return false;
    for(unsigned i=0;i<CAN_RULES;++i) if(!can_rule_valid(&s->can_cfg.rules[i])) return false;
    for(unsigned i=0;i<CAN_FILTERS;++i) if(s->can_cfg.filters[i].action>CAN_FILT_DROP) return false;
    return true;
}
static void log_event(Core *c, uint8_t code, uint8_t arg) {
    uint32_t up=c->now/1000;
    /* A run of the same sound event keeps its first and latest entry, so that a much used
     * mute key cannot push faults and restarts out of the log. */
    if((code==EVT_AMP || code==EVT_MUTE) && c->event_count>1) {
        EventLog *last=&c->events[(c->event_head+EVENTS_MAX-1)%EVENTS_MAX];
        if(last->code==code && c->events[(c->event_head+EVENTS_MAX-2)%EVENTS_MAX].code==code) {
            last->up_s=up; last->arg=arg;
            return;
        }
    }
    c->events[c->event_head]=(EventLog){up, code, arg};
    c->event_head=(uint8_t)((c->event_head+1)%EVENTS_MAX);
    if(c->event_count<EVENTS_MAX) ++c->event_count;
}
static uint32_t default_off_limit(const Core *c) {
    return power_eff_rap_ms(c);
}

/* A frame that does not fit is dropped whole and counted. */
APART static void send_prefixed(Core *c, uint8_t op, const uint8_t *head, unsigned hlen, const void *body, unsigned blen) {
    unsigned length=hlen+blen, used=(uint16_t)(c->tx_head-c->tx_tail), total=length+6, flen=length+1;
    if(TX_SIZE-used<total) { ++c->dropped; return; }
    uint8_t check=(uint8_t)(flen>>8^flen^op);
    const uint8_t *b=(const uint8_t *)body;
#define PUT(v) c->tx[c->tx_head++%TX_SIZE]=(uint8_t)(v)
    PUT(0x88); PUT(0x55); PUT(flen>>8); PUT(flen); PUT(op);
    for(unsigned i=0;i<hlen;++i) { PUT(head[i]); check^=head[i]; }
    for(unsigned i=0;i<blen;++i) { PUT(b[i]); check^=b[i]; }
    PUT(check);
#undef PUT
}
APART static void send(Core *c, uint8_t op, const uint8_t *data, unsigned length) { send_prefixed(c,op,0,0,data,length); }
APART uint8_t *core_be16(uint8_t *to, uint32_t v) { *to++=(uint8_t)(v>>8); *to++=(uint8_t)v; return to; }
APART uint8_t *core_be32(uint8_t *to, uint32_t v) { return core_be16(core_be16(to,v>>16),v); }
APART void core_sat_inc16(uint16_t *v) { if(*v<UINT16_MAX) ++*v; }
static uint8_t *put_be16(uint8_t *to, uint32_t v) { return core_be16(to,v); }
static uint8_t *put_be32(uint8_t *to, uint32_t v) { return core_be32(to,v); }
APART static void send1(Core *c, uint8_t op, uint8_t a) { send(c,op,&a,1); }
APART static void send2(Core *c, uint8_t op, uint8_t a, uint8_t b) { send(c,op,(uint8_t[]){a,b},2); }
APART static void event(Core *c, uint8_t a, uint8_t b, uint8_t d) { send(c,1,(uint8_t[]){a,b,d},3); }
APART static void ev(Core *c, uint8_t b, uint8_t d) { event(c,0,b,d); }
APART static void ev0(Core *c, uint8_t d) { ev(c,0,d); }
static void send_text(Core *c, uint8_t op, const char *text) {
    unsigned length=0;
    while(length<64 && text[length]) ++length;
    send(c,op,(const uint8_t *)text,length);
}
int core_host_tx(Core *c) { return c->tx_head==c->tx_tail ? -1 : c->tx[c->tx_tail++%TX_SIZE]; }
/* Starts the time and the counts for one speed. */
static void bus_probe_arm(Core *c) {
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
    if(FEATURE_CAN && c->bus_probe_state==1 && !c->baud_hold) bus_probe_arm(c);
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
    if(c->bus_tx_swd_dropped<UINT16_MAX) ++c->bus_tx_swd_dropped;
}

static void changed(Core *c) { c->dirty=true; c->dirty_at=c->now; }
static void put(Core *c, uint8_t *field, uint8_t value) {
    if(*field!=value) { *field=value; changed(c); }
}
/* Writing what is stored already must not cost a flash erase. */
static void put_all(Core *c, void *field, const void *value, unsigned n) {
    uint8_t *to=field; const uint8_t *from=value;
    while(n--) put(c,to++,*from++);
}
/* -- Sound and switched lines ----------------------------------------- */
/* Silence is immediate. Sound returns once the host is up and has not asked for silence. */
static void silence(Core *c, uint8_t why) { c->silent=true; c->sound_due=false; c->quiet_why=why; }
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
static void host_silence(Core *c, bool on) { c->host_silent=on; if(!on) sound(c,0); }
static bool line(const Core *c, uint8_t bit) { return c->set.lines&bit; }
static void amp_off(Core *c) { c->amp_session=c->amp_due=c->amp_want=false; }
static void antenna(Core *c, bool on) { c->out.antenna=on && line(c,LINE_ANTENNA) ? PIN_HIGH : PIN_LOW; }
/* 1 lets the host show video. Fail-closed: require wire AND any active CAN/host handbrake to say parked. */
static uint8_t brake_state(const Core *c) {
    if(!line(c,LINE_HANDBRAKE)) return 1;
    bool parked=c->handbrake;
    if(c->veh_host_valid) parked=parked && ((c->veh_host_flags&VEH_HANDBRAKE)!=0);
    if(c->can_handbrake_valid) parked=parked && c->can_handbrake;
    return parked ? 1 : 0;
}
static void can_levels_clear(Core *c) {
    c->can_reverse=c->can_night=c->can_handbrake=c->can_handbrake_valid=c->can_door_driver=false;
    c->can_pdc_level=0;
}
static void can_key_clear(Core *c) { c->can_swc_latched=false; c->can_swc_key=NONE; }
/* Forgets which door and key were last seen, so that the next frame counts as a change. */
static void can_edges_clear(Core *c) { can_key_clear(c); c->can_door_prev=false; }
static void can_signals_clear(Core *c) { can_levels_clear(c); can_edges_clear(c); }
static void bus_update_flags(Core *c) {
    bool hf=false, hr=false;
    for(unsigned i=0;i<CAN_FILTERS;++i) if(can_cfg(c)->filters[i].action) hf=true;
    for(unsigned i=0;i<CAN_RULES;++i) if(can_cfg(c)->rules[i].target) hr=true;
    c->bus_has_filters=hf; c->bus_has_rules=hr;
}
/* What the host asked to keep lit stays lit until it says otherwise, whatever else happens. */
static void panel_refresh(Core *c) { c->panel_host=c->panel_keep; ev(c,c->panel_keep ? 0x13 : 0x12,0); }
/* Like the original, these wait until the host has asked for the full state. */
static void line_command(Core *c, uint8_t bit, uint8_t reply, bool on) {
    if(!c->ready) return;
    put(c,&c->set.lines,(uint8_t)(on ? c->set.lines|bit : c->set.lines&~bit));
    ev(c,reply,on);
    if(bit==LINE_ANTENNA) antenna(c,on);
    if(bit==LINE_AMP) {
        /* The wish is stored either way. While power is going it must not start the amplifier. */
        bool blocked=on && (!audio_up(c) || !c->amp_session);
        /* A configured 6.5 s is a firm delay. Only the stock setting has the early 57 exception. */
        const AudioOptions *o=&c->set.audio;
        uint32_t free=o->amp_start_ds || (c->warm && o->amp_warm_ds) ? audio_amp_delay(c) : T_AMP_FREE;
        audio_note(c,blocked ? TRACE_AMP_BLOCKED : TRACE_AMP_REQUEST,on);
        if(blocked && c->audio.amp_blocked<UINT16_MAX) ++c->audio.amp_blocked;
        if(!on || (!blocked && !(c->amp_due && age(c,c->amp_at)<free))) c->amp_want=on;
        c->amp_explicit_off=!on;
    }
    if(bit==LINE_HANDBRAKE) ev(c,6,brake_state(c));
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
    uint8_t *flags=&c->set.audio.flags;
    if(*flags&AUDIO_KEEP_BEEP) put(c,flags,(uint8_t)(on ? *flags&~AUDIO_BEEP_IS_OFF : *flags|AUDIO_BEEP_IS_OFF));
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
static bool learned(const uint8_t *key) {
    for(unsigned i=0;i<CHANNELS;++i) if(key[i]!=NONE) return true;
    return false;
}
static uint8_t distance(const uint8_t *a, const uint8_t *b) {
    uint8_t worst=0;
    for(unsigned i=0;i<CHANNELS;++i) { uint8_t d=apart(a[i],b[i]); if(d>worst) worst=d; }
    return worst;
}
static bool idle(const Core *c, const uint8_t *sample) {
    for(unsigned i=0;i<CHANNELS;++i) if(sample[i]+4<c->baseline[i]) return false;
    return true;
}
/* Nearest learned key, provided no other key is almost as close. */
static uint8_t steering_match(const Core *c, const uint8_t *sample) {
    uint8_t best=NONE, near=NONE, second=NONE;
    if(idle(c,sample)) return NONE;
    for(uint8_t k=0;k<KEYS;++k) {
        if(!learned(c->set.steering[k])) continue;
        uint8_t d=distance(sample,c->set.steering[k]);
        if(d<near) { second=near; near=d; best=k; } else if(d<second) second=d;
    }
    uint8_t tol=c->set.policy.key_tol ? c->set.policy.key_tol : 25;
    return near<=tol && near<(second>2 ? second-2 : 0) ? best : NONE;
}
static uint8_t level_of(const uint8_t *sample) {
    uint8_t low=NONE;
    for(unsigned i=0;i<CHANNELS;++i) if(sample[i]<low) low=sample[i];
    return low/5>50 ? 50 : low/5;
}
static void key_list(Core *c) {
    for(uint8_t k=0;k<KEYS;++k) send2(c,0x36,k,level_of(c->set.steering[k]));
}
static void steer_option(Core *c, bool on) {
    put(c,&c->set.lines,(uint8_t)(on ? c->set.lines|LINE_STEER_OPT : c->set.lines&~LINE_STEER_OPT));
    event(c,0x10,0x50,on);
}
static void steering_store(Core *c, uint8_t key) {
    if(!c->learning || key>=KEYS || idle(c,c->in.steering)) return;
    if(line(c,LINE_STEER_OPT)) steer_option(c,false);      /* A wired key ends the option. */
    for(unsigned i=0;i<CHANNELS;++i) put(c,&c->set.steering[key][i],c->in.steering[i]);
    send2(c,0x36,key,level_of(c->set.steering[key]));
}
static void user_mute(Core *c, bool mute);
static uint32_t infrared_word(uint8_t request);
static void ir_enqueue(Core *c, uint32_t word) {
    if(!word) return;
    if(!c->out.infrared && c->ir_head==c->ir_tail) { c->out.infrared=word; return; }
    uint8_t next=(uint8_t)((c->ir_head+1u)&3u);
    if(next!=c->ir_tail) { c->ir_q[c->ir_head]=word; c->ir_head=next; }
}
static void dispatch_key(Core *c, uint8_t key, uint8_t trigger) {
    if(FEATURE_MACROS) for(unsigned i=0;i<MACROS;++i) {
        const Macro *m=&c->set.macros[i];
        if(!m->action || m->key!=key || m->trigger!=trigger) continue;
        switch(m->action) {
        case MACRO_MUTE: user_mute(c,!c->user_muted); ev0(c,c->user_muted ? 2 : 3); break;
        case MACRO_FAN: if(!c->set.policy.fan_on_c) c->out.fan=m->arg ? PIN_HIGH : PIN_LOW; break;
        case MACRO_BACKLIGHT: put(c,&c->set.backlight,m->arg); send2(c,0x0B,4,c->set.backlight); break;
        case MACRO_INFRARED: ir_enqueue(c,infrared_word(m->arg)); break;
        case MACRO_REMAP: send2(c,0x34,m->arg,trigger); break;
        default: break;
        }
        return;
    }
    send2(c,0x34,key,trigger);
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
static void key_held(Core *c) {
    static const uint16_t limit[7]={0,0,2000,5000,10000,20000,6000};
    Press *p=&c->press;
    if(p->key==NONE) return;
    uint8_t mode=c->set.mode[p->key];
    if(p->held<UINT16_MAX) ++p->held;
    if(mode<2 && !p->sent) {
        if(p->held<T_PRESS) return;
        p->sent=true; p->held=0; beep(c); key_event(c,p->key,false);
    } else if(mode==1 && p->held>=(p->repeats ? 100 : 500)) {
        p->held=0;
        if(!(p->repeats&1)) beep(c);
        p->repeats=p->repeats==2 ? 1 : p->repeats+1;
        key_event(c,p->key,true);
    } else if(mode>=2 && !p->sent && p->held>=limit[mode]) {
        p->sent=true; beep_long(c); key_event(c,p->key,true);
    }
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
        key_released(c); c->press.key=NONE; c->steer_filter=(Debounce){NONE,NONE,0};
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
static void panel_keys(Core *c) {
    for(unsigned r=0;r<PANEL_ROWS;++r) {
        Debounce *d=&c->panel_filter[r];
        uint8_t level=c->in.panel[r];
        /* Converter noise of a few counts is the same press. */
        if(apart(level,d->raw)<=3) level=d->raw;
        if(!settle(d,level,T_PANEL_KEY)) continue;
        if(c->panel_down!=NONE) { send2(c,0xC4,c->panel_down,0); c->panel_down=NONE; }
        if(level>=0xF0) continue;
        if(c->panel_learning) { panel_learn(c,r,level); continue; }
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
static void send_bits(Core *c) {
    for(uint8_t i=0;i<16;++i) send2(c,0x0C,i,c->set.bits[i/8]>>i%8&1);
}
static void send_reverse(Core *c) { ev(c,0x23,c->reverse ? 3 : 2); }
APART static void announce(Core *c) {
    const Settings *s=&c->set;
    uint8_t modes[2*KEYS];
    /* The host takes the panel over, dark until it asks for it. */
    if(!c->ready) {
        c->panel_host=c->panel_keep;
        if(c->panel_on) panel_refresh(c);
    }
    c->temp_mute_until=0;                        /* The short mute ends. The second one, PA13, runs on. */
    bool again=c->ready;
    c->ready=true;
    event(c,1,0x21,1); ev(c,5,0xF2); ev(c,0x96,c->panel_keep);
    if(!c->greeted) { c->greeted=true; ev(c,0x11,0xDD); }
    send(c,0x0A,(uint8_t[]){s->mask,0,0},3);
    send_bits(c);
    send_text(c,0xE0,build_version);
    send(c,0xB5,s->tuple,4);
    send(c,0x7E,(uint8_t[]){2,s->threshold[0],s->threshold[1]},3);
    ev0(c,0x70);
    send(c,0x61,s->protocol,2);
    ev(c,0x7A,s->can_opt);
    send(c,0x67,s->baud,3);
    ev(c,0x15,0x0E); ev(c,4,c->source); ev0(c,1); ev0(c,c->host_silent ? 4 : 5);
    ev(c,0x22,0); ev(c,0x24,line(c,LINE_HANDBRAKE)); ev(c,0x62,line(c,LINE_ANTENNA)); ev(c,5,0xF2);
    ev(c,0x30,!c->beep_off); ev(c,0x56,line(c,LINE_AMP));
    send_text(c,0xEF,"_ivd");
    send1(c,0xC0,1);
    send2(c,0x0B,4,s->backlight); send2(c,0x0B,6,s->gain);
    for(uint8_t i=0;i<KEYS;++i) { modes[2*i]=i; modes[2*i+1]=s->mode[i]; }
    send(c,0x33,modes,sizeof modes);
    for(uint8_t i=0;i<4;++i) send2(c,6,0x23+i,s->window[i]);
    ev0(c,c->user_muted ? 2 : 3);
    ev0(c,c->acc ? 0x31 : 0x32);
    send_reverse(c);
    /* Asking again must not push back a sound that is already on its way. */
    if(c->silent && c->quiet_why==QUIET_POWER) c->quiet_why=QUIET_START;
    if(!again || !c->sound_due) sound(c,T_SOUND);
    antenna(c,true);
    /* Not while power is going: it would take back a stop that is under way. */
    if(audio_up(c) && !c->amp_session) {
        c->amp_session=c->amp_due=true;
        c->amp_at=c->now;
    }
}
static void ask_reboot(Core *c) {
    if(!c->reboot) { c->reboot=true; c->reboot_at=c->now; amp_off(c); }
}
static void alive(Core *c) { c->alive=true; c->cycles=0; }
/* Nothing on the panel to wait for: it is on, the host controls it, or the camera has it. */
static bool settled(const Core *c) { return c->panel_on || c->ready || c->reverse; }
static void lag(Core *c) { c->mute_at=c->now; c->lagging=true; }
/* The host is up. Without a configured lag the sound follows at once, as with the original. */
static void unmute(Core *c) {
    if(!c->muted) return;
    c->muted=c->resuming=false;
    if(c->set.policy.unmute_lag_ds) lag(c);
    else c->lagging=false;
}
static void drop_user_mute(Core *c) {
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
static void power_command(Core *c, uint8_t code) {
    switch(code) {
    case 0x56: case 0x60:
        alive(c); ev(c,0x89,code); c->temp_mute_until=0;
        if(code==0x56) {                         /* Unlike 60, also ends a mute by the user. */
            if(c->set.policy.unmute_lag_ds) user_mute(c,false);
            else c->user_muted=c->mute_kept=false;
        }
        if(c->resuming && !settled(c)) c->host_back=true; else unmute(c);
        break;
    case 0x5D: case 0x70: ask_reboot(c); break;
    case 0x5F:
        if(c->power==PWR_ASK) {
            power_mgr_on_suspend_ack(c,age(c,c->since));
            event(c,0xFC,0xCF,1); ev(c,0x89,0x54);
            c->power=PWR_CONFIRM; c->since=c->learn_at=c->now;
        }
        break;
    case 0x61: if(c->power==PWR_CONFIRM) c->power=PWR_SETTLE; break;
    case 0x62: if(c->power==PWR_SETTLE) { c->power=PWR_SUSPEND; c->since=c->now; } break;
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
/* The host's sound source. Reported when it changes. Choosing one ends a call. */
/* In reverse the original leaves the source, a call and a soft off alone. */
static void source(Core *c, uint8_t code) {
    if(c->reverse || (c->source==code && !c->call)) return;
    if(code==0) event(c,1,0x10,0);
    if(code==0x15) ev(c,0xFD,0x82);
    /* The original reports the radio a little after leaving the idle source. */
    if(!c->source && code && code!=7) c->radio_at=c->now|1u;
    if(!code) { quiet_for(c,QUIET_SOURCE,T_RADIO_MUTE); } else idle_left(c);
    if(c->set.audio.source_mute_10ms && code!=c->source) c->source_until=(c->now+c->set.audio.source_mute_10ms*10u)|1u;
    c->source=code; ev(c,4,code);
    /* While the host stays idle the original keeps saying so. */
    c->idle_at=code ? 0 : (c->now+T_IDLE_FIRST)|1u;
    if(c->call) { c->call=false; ev0(c,0x11); }
}
/* Asks the host to return to what played before the call, which lasts until a source is chosen. */
static void call_ended(Core *c) {
    uint8_t was=c->source;
    c->source=0x0E; ev0(c,0x11);
    if(was==0x0E || was==4) { c->call=false; ev(c,4,0x0E); return; }
    ev(c,0x10,was==0x15 ? 0x0B : (uint8_t)((was&0xF0)*2+(was&0x0F)));
}
APART static void state_command(Core *c, uint8_t code) {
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
    case 0x00: announce(c); break;
    case 0x01: if(c->reverse) break; c->idle_at=0; drop_user_mute(c); c->muted=true; c->resuming=false; if(!c->soft && !c->soft_at) { c->soft_at=c->now|1; amp_off(c); } break;
    case 0x02: case 0x03: case 0x04: ev(c,0x21,(uint8_t)(code+5)); break;
    case 0x05: case 0x06:
        if(c->reverse && !c->user_muted) {       /* Ignored, except to drop the mute that would return. */
            if(c->mute_kept) { c->mute_kept=false; ev0(c,3); }
            break;
        }
        if(code==0x05) { mute_toggle(c); break; }
        user_mute(c,false);
        if(c->resuming) c->host_back=true;
        else if(c->muted) { c->muted=false; lag(c); }
        ev0(c,3); break;
    case 0x18: case 0x1B: if(!c->call) source(c,code==0x18 ? 8 : 0x0E); break;
    case 0x1C:                                   /* A call starts, or ends if there is one. */
        if(c->reverse) break;
        if(c->call) call_ended(c); else {
            idle_left(c);
            if(!c->source) c->radio_at=c->now|1u;
            c->call=true; c->idle_at=0; ev0(c,0x10);
        }
        break;
    case 0x32: ev(c,0x22,1); break;
    case 0x52:                                   /* Too soon after the last one: ignored without an answer. */
        if(c->beep_from && age(c,c->beep_from)<T_BEEP_AGAIN) break;
        if(!c->beep_off) c->beep_from=c->now|1u;
        beep(c); break;
    case 0x42: case 0x43: line_command(c,LINE_HANDBRAKE,0x24,code&1); break;
    case 0x56: case 0x57: line_command(c,LINE_AMP,0x56,code&1); break;
    case 0x62: case 0x63: line_command(c,LINE_ANTENNA,0x62,code&1); break;
    case 0x76: case 0x77:                        /* Two fixed infrared codes, each confirmed. */
        ir_enqueue(c,code&1 ? 0xFB03FF00u : 0xFB02FF00u);
        ev(c,0x79,code&1); break;
    case 0xA0: host_silence(c,false); ev0(c,5); break;
    case 0xA2: silence(c,QUIET_HOST); /* fall through */
    case 0xA1: host_silence(c,true); ev0(c,4); break;
    case 0x53: case 0x54: beep_switch(c,code==0x54); break;
    case 0x96: case 0x97: c->panel_keep=code&1; ev(c,0x96,code&1); panel_refresh(c); break;
    case 0xA3: c->acc_pulse=10; break;
    case 0xC4: case 0xC5: c->cam_host=code&1; ev(c,0x23,(uint8_t)(2+(code&1))); break;
    case 0xC6: case 0xC7: c->panel_host=code&1; ev(c,(uint8_t)(0x12+(code&1)),0); break;
    case 0xDB: case 0xDC: {
        uint8_t on=code==0xDC;
        put(c,&c->set.bits[1],(uint8_t)(on ? c->set.bits[1]|0x80u : c->set.bits[1]&~0x80u));
        send2(c,0x0C,15,on); break;
    }
    case 0xF5: case 0xF6: ev(c,0xF5,code==0xF6); break;
    default: break;
    }
}
static void steering_command(Core *c, uint8_t code) {
    if(code==1) { c->learning=true; c->learn_at=c->now; event(c,0x10,0x80,1); }
    else if(code==0) { c->learning=false; event(c,0x10,0x80,0); }
    else if(code==2) {
        c->learning=false;
        for(unsigned k=0;k<KEYS;++k) for(unsigned i=0;i<CHANNELS;++i) put(c,&c->set.steering[k][i],NONE);
        event(c,0x10,0x10,0); event(c,0x10,0x50,line(c,LINE_STEER_OPT)); key_list(c);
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
        for(unsigned r=0;r<PANEL_ROWS;++r) for(unsigned i=0;i<PANEL_KEYS;++i) {
            put(c,&c->set.panel[r][i][0],NONE); put(c,&c->set.panel[r][i][1],NONE);
        }
    } else if(code!=4) return;
    panel_list(c);
}
static void count(uint16_t *counter) { core_sat_inc16(counter); }
static unsigned host_queue(const Core *c);
static void bus_tap_emit(Core *c, uint8_t dir, uint8_t flags, const uint8_t *data, unsigned n) {
    if(!FEATURE_CAN || !(c->bus_tap_mask&(dir ? 2u : 1u)) || !n || n>240) return;
    if(host_queue(c)+n+12>BUS_TX_LIMIT) return;  /* Never drop real 0xE9 traffic for tap mirroring. */
    uint8_t hdr[5]={1, dir, (uint8_t)(c->now>>8), (uint8_t)c->now, flags};
    send_prefixed(c,0xF5,hdr,sizeof hdr,data,n);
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
    const Health *h=&c->health;
    uint32_t up=c->now/1000;
    uint16_t dropped=sat16(c->dropped), bad=sat16(c->bad_frames);
#define TWO(v) (uint8_t)((v)>>8), (uint8_t)(v)
    const uint8_t report[]={1, h->reset_cause, h->storage, (uint8_t)c->power, TWO(h->boots), TWO(h->faults),
        TWO(h->stack_free), TWO(up>>16), TWO(up), TWO(dropped), TWO(bad),
        c->trial[0], c->trial[1], c->trial[2], c->trial[3]};
#undef TWO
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
    if(stale(c)) want=true;
    else if(c->soc_temp>=pol->fan_on_c) want=true;
    else if(c->soc_temp<=pol->fan_off_c) want=false;
    if(want!=c->fan_auto) {
        c->fan_auto=want;
        log_event(c,want ? EVT_FAN_ON : EVT_FAN_OFF,c->soc_temp);
    }
    c->out.fan=c->fan_auto ? PIN_HIGH : PIN_LOW;
}
APART static void policy_command(Core *c, const uint8_t *p, unsigned n) {
    if(n<1) return;
    Policy *pol=&c->set.policy;
    if(p[0]==0) {
        send_prefixed(c,0xF1,(uint8_t[]){0},1,pol,sizeof *pol);
    } else if(p[0]==1 || p[0]==4) {
        Policy trial=*pol;
        bool single=p[0]==1;
        bool valid=single ? n==3 && p[1]<sizeof(Policy) : n==1+sizeof(Policy);
        if(valid) {
            if(single) ((uint8_t *)&trial)[p[1]]=p[2];
            else for(unsigned i=0;i<sizeof(Policy);++i) ((uint8_t *)&trial)[i]=p[i+1];
        }
        /* The two policies share a limit, so a change to either is checked against the other. */
        if(!valid || !policy_valid(&trial) || !power_policy_valid(&c->set.power_cfg,&trial)) {
            send(c,0xF1,(uint8_t[]){0xFF,p[0],single && n>1 ? p[1] : NONE},3);
            return;
        }
        bool grace=pol->acc_grace_s!=trial.acc_grace_s;
        if(pol->fan_on_c && !trial.fan_on_c && c->power==PWR_RUN) c->out.fan=PIN_HIGH;
        put_all(c,pol,&trial,sizeof trial);
        if(grace && c->acc) c->off_limit=default_off_limit(c);
        if(single) send(c,0xF1,p,3);
        else send2(c,0xF1,4,0);
    } else if(p[0]==5 && n==2 && p[1]<2) {
        /* Unlike 01 00 05, repeating it changes nothing. */
        /* Explicit off also cancels a mute parked temporarily for reversing tones. */
        if(c->user_muted!=(bool)p[1]) mute_toggle(c);
        else if(!p[1]) c->mute_kept=false;
        send(c,0xF1,(uint8_t[]){5,p[1]},2);
    } else if(p[0]==6 && n==4) {
        /* Host-reported vehicle state bridge: flags, speed_kmh, illum_pct. */
        bool prev_door=c->veh_host_flags&VEH_DOOR_DRIVER;
        c->veh_host_flags=p[1]; c->veh_speed_kmh=p[2]; c->veh_illum_pct=p[3];
        c->veh_host_at=c->now; c->veh_host_valid=true;
        if(!prev_door && (p[1]&VEH_DOOR_DRIVER)) power_mgr_on_door_change(c,true);
        send(c,0xF1,(uint8_t[]){6,p[1],p[2],p[3]},4);
    } else if(p[0]==2 && n==2 && p[1]<=150) {
        bool hot=pol->overtemp_c && p[1]>=pol->overtemp_c;
        if(hot && !c->overtemp) {
            log_event(c,EVT_OVERTEMP,p[1]);
            if(c->set.audio.flags&AUDIO_BEEP_WARN) beeps(c,3);
        }
        c->overtemp=hot;
        c->soc_temp=p[1]; c->temp_at=c->now; c->temp_seen=true;
        update_thermal_fan(c);
        send(c,0xF1,(uint8_t[]){2,c->soc_temp,(uint8_t)(c->out.fan==PIN_HIGH)},3);
    } else if(p[0]==3 && n>=5 && p[4]<=100) {
        for(unsigned i=0;i<3;++i) put(c,&pol->rgb[i],p[1+i]>254 && p[1+i]!=NONE ? 254 : p[1+i]);
        put(c,&pol->rgb_night_pct,p[4]);
        send(c,0xF1,(uint8_t[]){3,pol->rgb[0],pol->rgb[1],pol->rgb[2],pol->rgb_night_pct},5);
    } else send(c,0xF1,(uint8_t[]){0xFF,p[0],NONE},3);
}
APART static void send_diag(Core *c) {
    uint8_t dig_in=(uint8_t)((c->acc ? 1 : 0)|(c->reverse ? 2 : 0)|(c->handbrake ? 4 : 0)
        |(c->out.mute==PIN_HIGH ? 8 : 0));       /* The second mute, for which dig_out has no room. */
    uint8_t dig_out=(uint8_t)((c->out.supply==PIN_HIGH ? 1 : 0)|(c->out.host_power==PIN_HIGH ? 2 : 0)
        |(c->out.panel==PIN_HIGH ? 4 : 0)|(c->out.acc_out==PIN_HIGH ? 8 : 0)
        |(c->out.fan==PIN_HIGH ? 16 : 0)|(c->out.unmute==PIN_HIGH ? 32 : 0)
        |(c->out.amp==PIN_HIGH ? 64 : 0)|(c->out.antenna==PIN_HIGH ? 128 : 0));
    const Health *h=&c->health;
    uint32_t hw_baud=h->bus_hw_baud ? h->bus_hw_baud : c->out.baud;
    uint16_t baud100=(uint16_t)(hw_baud/100u);
    uint8_t d[58+AUDIO_DIAG-1], *to=d;
#define LOW(v) (uint8_t)((v)>255u ? 255u : (v))
    *to++=1; *to++=c->in.supply; *to++=c->in.light; *to++=c->in.panel[0]; *to++=c->in.panel[1]; *to++=c->in.knob;
    for(unsigned i=0;i<CHANNELS;++i) *to++=c->in.steering[i];
    *to++=dig_in; *to++=dig_out; *to++=c->out.backlight; *to++=c->soc_temp;
    to=put_be16(to,h->bus_errors); to=put_be16(to,c->bus_rx_bytes); to=put_be16(to,c->bus_tx_bytes);
    *to++=LOW(h->bus_ore); *to++=LOW(h->bus_fe); *to++=LOW(h->bus_ne); *to++=LOW(h->bus_ovf);
    to=put_be16(to,baud100);
    /* Appended later. Readers of the first 29 bytes are not affected. */
    to=put_be16(to,h->bus_ore); to=put_be16(to,h->bus_fe); to=put_be16(to,h->bus_ne); to=put_be16(to,h->bus_ovf);
    to=put_be32(to,c->bus_rx_bytes); to=put_be32(to,c->bus_tx_bytes); to=put_be32(to,c->bus_sent);
    to=put_be16(to,c->bus_rx_dropped); to=put_be16(to,c->bus_tx_dropped); to=put_be16(to,c->bus_bad);
    *to++=h->bus_tx_on; *to++=c->set.gain; *to++=c->mute_reason;
    audio_diag(c,to);                            /* Bytes 58..69 of the frame. */
#undef LOW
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
    unsigned start=(c->event_head+EVENTS_MAX-c->event_count)%EVENTS_MAX;
    for(unsigned i=0;i<c->event_count;++i) {
        const EventLog *e=&c->events[(start+i)%EVENTS_MAX];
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
    if(ok) { c->save_failures=0; if(c->saves<UINT16_MAX) ++c->saves; }
    else {
        if(c->save_failures<255) ++c->save_failures;
        changed(c);
    }
}
void core_confirmed(Core *c, bool ok) { send(c,0xF4,(uint8_t[]){4,ok ? 0 : 1},2); }
APART static void send_audio_trace(Core *c) {
    uint8_t data[AUDIO_TRACE];
    send(c,0xF4,data,audio_trace(c,data));
}
APART static void maint_command(Core *c, const uint8_t *p, unsigned n) {
    if(n<1) return;
    if(p[0]==1 && n==1) {
        uint8_t prev_fan=c->set.policy.fan_on_c;
        Policy stock;
        policy_default(&stock);
        put_all(c,&c->set.policy,&stock,sizeof stock);
        if(c->acc) c->off_limit=default_off_limit(c);
        if(prev_fan && c->power==PWR_RUN) c->out.fan=PIN_HIGH;
        send(c,0xF4,(uint8_t[]){1,0},2);
    } else if(p[0]==2) {
        unsigned len=0;
        while(len<64 && build_version[len]) ++len;
        send_prefixed(c,0xF4,(uint8_t[]){2, FEATURE_BITS>>24, FEATURE_BITS>>16&0xFF, FEATURE_BITS>>8&0xFF, FEATURE_BITS&0xFF},5,build_version,len);
    } else if(p[0]==3 && n==1) {
        Health *h=&c->health;
        h->bus_errors=h->bus_ore=h->bus_fe=h->bus_ne=h->bus_ovf=h->bus_dma_hwm=0;
        c->bus_rx_bytes=c->bus_tx_bytes=c->bus_sent=0;
        c->bus_rx_frames=c->bus_valid_frames=c->bus_tx_frames=0;
        c->bus_rx_dropped=c->bus_rx_dropped_bytes=c->bus_tx_dropped=c->bus_tx_swd_dropped=c->bus_bad=0;
        c->bus_auto_acks=c->bus_dedup_dropped=c->bus_filtered_dropped=c->bus_tx_hwm=0;
        c->bus_base[0]=c->bus_base[1]=c->bus_base[2]=c->bus_base[3]=0;
        c->bus_drop_base[0]=c->bus_drop_base[1]=c->bus_bad_base=0;
        c->bus_fe_logged=c->bus_drop_logged=c->bus_bad_logged=false;
        c->bus_probe_valid0=0; c->bus_probe_fe0=0;      /* A running probe compares with these. */
        c->bus_baud_mismatch=false; c->bus_lost=false; c->bus_clear=true;
        send(c,0xF4,(uint8_t[]){3,0},2);
    } else if(p[0]==4 && n==5 && !c->confirm_request) {
        uint32_t id=0;
        for(unsigned i=1;i<=4;++i) id=(id<<8)|p[i];
        if(c->confirm_armed && c->confirm_id==id && age(c,c->confirm_arm_at)<=5000u) {
            c->confirm_armed=false; c->confirm_request=true;
        } else {
            c->confirm_armed=true; c->confirm_id=id; c->confirm_arm_at=c->now;
            send(c,0xF4,(uint8_t[]){4,2},2);
        }
    } else if(p[0]==5 && n==1) {
        const Health *h=&c->health;
        uint8_t status[22], *to=status;
        *to++=5;
        to=put_be32(to,h->image_id);
        *to++=h->reset_flags; *to++=h->fault_ipsr;
        to=put_be32(to,h->fault_sp);
        to=put_be16(to,h->uart_ore); to=put_be16(to,h->uart_fe); to=put_be16(to,h->uart_ovf);
        *to++=!c->set.policy.fan_on_c ? 0 : stale(c) ? 2 : 1;
        *to++=c->overtemp; *to++=c->save_failures;
        to=put_be16(to,c->saves);
        send(c,0xF4,status,(unsigned)(to-status));
    } else if(p[0]==8 && n==1) {
        /* The stored settings as they are in memory, macros excluded (F4 06 has those). */
        send_prefixed(c,0xF4,(uint8_t[]){8},1,&c->set,offsetof(Settings,macros));
    } else if(FEATURE_MACROS && p[0]==6 && n==1) {
        send_prefixed(c,0xF4,(uint8_t[]){6},1,c->set.macros,sizeof c->set.macros);
    } else if(FEATURE_MACROS && p[0]==7 && n==6 && p[1]<MACROS) {
        Macro m={p[2],p[3],p[4],p[5]};
        bool valid=macro_valid(&m);
        if(valid) put_all(c,&c->set.macros[p[1]],&m,sizeof m);
        send(c,0xF4,(uint8_t[]){7,p[1],valid ? 0 : 1},3);
    } else if(FEATURE_AUDIO_LOG && p[0]==9 && n==1) {
        send_audio_trace(c);
    } else if(FEATURE_AUDIO_LOG && p[0]==10 && (n==1 || (n==2 && p[1]==1))) {
        uint8_t data[AUDIO_STATS];
        if(n==2) audio_clear(c);
        audio_stats(c,data);
        send(c,0xF4,data,sizeof data);
    } else if(p[0]==11 && n==1) {
        send_prefixed(c,0xF4,(uint8_t[]){11},1,&c->set.audio,sizeof c->set.audio);
    } else if(p[0]==12) {
        AudioOptions wanted;
        bool valid=n==1+sizeof wanted;
        for(unsigned i=0;valid && i<sizeof wanted;++i) ((uint8_t *)&wanted)[i]=p[1+i];
        valid=valid && audio_options_valid(&wanted);
        if(valid) {
            /* Whether beeps are off is a state of its own, which only the option to keep it stores. */
            wanted.flags=(uint8_t)(wanted.flags&~AUDIO_BEEP_IS_OFF);
            if((wanted.flags&AUDIO_KEEP_BEEP) && c->beep_off) wanted.flags|=AUDIO_BEEP_IS_OFF;
            put_all(c,&c->set.audio,&wanted,sizeof wanted);
        }
        send(c,0xF4,(uint8_t[]){12,valid ? 0 : 1},2);
    }
}
/* What a frame tells about the host. Our own tools' requests tell nothing. */
static uint8_t heard_in(uint8_t op, const uint8_t *p, unsigned n) {
    if((op>=0xF0 && op<=0xF6) || op==0xEB) return 0;
    if(op!=0x01) switch(op) {
    case 0x06: case 0x0A: case 0x0B: case 0x0C: case 0x32: case 0x61: case 0x67: case 0x7E: case 0x7F: case 0xB6:
        return HEARD_SETTING;
    default: return HEARD_OTHER;
    }
    if(n>=2 && p[0]==0xAA && (p[1]==0x56 || p[1]==0x60)) return HEARD_UP;
    return n>=2 && !p[0] && !p[1] ? HEARD_INIT : HEARD_STATE;
}
static bool veh_moving(const Core *c) {
    return (c->veh_host_flags&VEH_MOVING) || c->veh_speed_kmh;
}
APART static void send_can_status(Core *c) {
    const Health *h=&c->health;
    const CanConfig *cc=&c->set.can_cfg;
    uint32_t hw_baud=h->bus_hw_baud ? h->bus_hw_baud : c->out.baud;
    uint32_t req_baud=baud_of(c->set.baud);
    uint8_t st=(uint8_t)((c->bus_baud_mismatch ? 1 : 0)|(c->bus_lost ? 2 : 0)|(c->bus_tap_mask ? 4 : 0)
        |(c->veh_host_valid ? 8 : 0)|(veh_moving(c) ? 16 : 0)|(c->can_reverse || (c->veh_host_flags&VEH_REVERSE) ? 32 : 0)
        |(c->can_night || (c->veh_host_flags&VEH_NIGHT) ? 64 : 0)
        |(c->can_door_driver || (c->veh_host_flags&VEH_DOOR_DRIVER) ? 128 : 0));
    uint16_t rx_age=c->bus_ever_rx ? sat16(age(c,c->bus_last)) : UINT16_MAX;
    uint16_t val_age=c->bus_rx_frames ? sat16(age(c,c->bus_last_valid)) : UINT16_MAX;
    uint8_t d[55], *to=d;
    *to++=0; *to++=c->set.protocol[0]; *to++=c->set.protocol[1]; *to++=c->set.can_opt;
    to=put_be32(to,hw_baud); to=put_be32(to,req_baud);
    *to++=(uint8_t)(c->baud_hold ? 1 : 0);
    *to++=cc->profile; *to++=c->bus_det_profile; *to++=cc->uart_mode;
    *to++=cc->auto_ack_ms; *to++=cc->flags; *to++=st;
    to=put_be32(to,c->bus_rx_frames); to=put_be32(to,c->bus_tx_frames);
    to=put_be16(to,c->bus_auto_acks); to=put_be16(to,c->bus_rx_dropped_bytes);
    to=put_be16(to,c->bus_tx_swd_dropped); to=put_be16(to,c->bus_dedup_dropped);
    to=put_be16(to,c->bus_filtered_dropped); to=put_be16(to,h->bus_dma_hwm);
    to=put_be16(to,c->bus_tx_hwm); to=put_be16(to,rx_age); to=put_be16(to,val_age);
    *to++=c->bus_last_len;
    for(unsigned i=0;i<8;++i) *to++=c->bus_last_frame[i];
    *to++=0;                                     /* Reserved. Readers expect 56 bytes. */
    send(c,0xF5,d,(unsigned)(to-d));
}
static void bus_probe_start(Core *c);
static void bus_probe_stop(Core *c, uint8_t state);
APART static void can_command(Core *c, const uint8_t *p, unsigned n) {
    if(n<1) return;
    if(p[0]==0 && n==1) { send_can_status(c); }
    else if(p[0]==1 && n==2 && p[1]<=3) { c->bus_tap_mask=p[1]; send2(c,0xF5,1,p[1]); }
    else if(p[0]==2 && n>=3 && p[1]<=1) {
        if(veh_moving(c)) { send(c,0xF5,(uint8_t[]){2,p[1],1},3); return; }
        if(p[1]==0) { for(unsigned i=2;i<n;++i) core_bus(c,p[i]); }
        else bus_send_raw(c,p+2,n-2,true);
        send(c,0xF5,(uint8_t[]){2,p[1],0},3);
    } else if(p[0]==3 && n==2 && p[1]<=2) {
        const CanConfig *cc=&c->set.can_cfg;
        const void *src=p[1]==0 ? (const void *)cc : p[1]==1 ? (const void *)cc->rules : (const void *)cc->filters;
        unsigned slen=p[1]==0 ? 8u : p[1]==1 ? sizeof cc->rules : sizeof cc->filters;
        send_prefixed(c,0xF5,(uint8_t[]){3,p[1]},2,src,slen);
    } else if(p[0]==4 && n==9) {
        CanConfig head={.profile=p[1], .uart_mode=p[2], .auto_ack_ms=p[3], .flags=p[4],
            .silent_s=p[5], .stuck_key_ds=p[6], .reserved={p[7],p[8]}};
        bool ok=can_head_valid(&head);
        if(ok) put_all(c,&c->set.can_cfg,p+1,8);
        send2(c,0xF5,4,ok ? 0 : 1);
    } else if(p[0]==5 && n==6 && p[1]<CAN_FILTERS) {
        bool ok=p[3]<=CAN_FILT_DROP;
        if(ok) {
            put_all(c,&c->set.can_cfg.filters[p[1]],p+2,sizeof(CanFilter));
            c->dedup_len[p[1]]=0;
            bus_update_flags(c);
        }
        send(c,0xF5,(uint8_t[]){5,p[1],ok ? 0 : 1},3);
    } else if(p[0]==6 && n==10 && p[1]<CAN_RULES) {
        CanRule r={p[2],p[3],p[4],p[5],p[6],p[7],p[8],p[9]};
        bool ok=can_rule_valid(&r);
        if(ok) { put_all(c,&c->set.can_cfg.rules[p[1]],&r,sizeof r); bus_update_flags(c); }
        send(c,0xF5,(uint8_t[]){6,p[1],ok ? 0 : 1},3);
    } else if(p[0]==7 && n==1) {
        for(unsigned i=0;i<sizeof c->set.can_cfg;++i) put(c,(uint8_t *)&c->set.can_cfg+i,0);
        can_signals_clear(c); bus_update_flags(c);
        send2(c,0xF5,7,0);
    } else if(p[0]==8 && n==2 && p[1]<=1) {
        if(p[1]==1) bus_probe_start(c);
        else if(c->bus_probe_state==1) bus_probe_stop(c,0);
        uint32_t b=c->bus_probe_baud ? c->bus_probe_baud : baud_of(c->set.baud);
        uint8_t out[7]={8,c->bus_probe_state};
        put_be32(out+2,b); out[6]=c->bus_det_profile;
        send(c,0xF5,out,sizeof out);
    } else if(p[0]==9 && n==1) {
        static const uint8_t pat[4]={0xAA, 0x55, 0xF5, 0x09};
        c->bus_lb_active=true; c->bus_lb_pos=0; c->bus_lb_at=c->now;
        bus_send_raw(c,pat,sizeof pat,false);
    } else {
        send2(c,0xF5,0xFF,p[0]);
    }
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
APART static void power_mgr_cmd(Core *c, const uint8_t *p, unsigned n) {
    uint8_t reply[80];
    bool dirty=false;
    unsigned rlen=power_mgr_command(c,p,n,reply,sizeof reply,veh_moving(c),&dirty);
    if(dirty) {
        if(c->acc) c->off_limit=default_off_limit(c);
        changed(c);
    }
    if(rlen) send(c,0xF6,reply,rlen);
}
APART static void command(Core *c, uint8_t op, const uint8_t *p, unsigned n) {
    Settings *s=&c->set;
    c->heard|=heard_in(op,p,n);
    switch(op) {
    case 0x01:
        if(n<2) break;
        if(p[0]==0xAA) power_command(c,p[1]);
        else if(p[0]==0) state_command(c,p[1]);
        else if(p[0]==9) ir_enqueue(c,infrared_word(p[1]));
        else if(p[0]==0x10) steering_command(c,p[1]);
        else if(p[0]==1 && p[1]==0x11) source(c,0);
        else if(p[0]==1 && p[1]==0x20) event(c,0xA1,2,0x5B);
        else if(p[0]==2 && p[1]>=0xA0 && p[1]<=0xA4) event(c,2,0xA0,(uint8_t)(p[1]==0xA1 ? 0 : p[1]-0xA0));
        else if(p[0]==0x0A && p[1]==0x40) ev(c,0x11,0x2B);
        else if(p[0]==0x7A) { put(c,&s->can_opt,p[1]); ev(c,0x7A,s->can_opt); }
        break;
    case 0x06:
        if(n>=2 && p[0]==0x20 && p[1]!=NONE) { c->heartbeat=p[1]; c->heartbeat_at=c->now; break; }
        if(n<2 || p[0]<0x23 || p[0]>0x26 || p[1]>=(p[0]&1 ? 24 : 60)) break;
        put(c,&s->window[p[0]-0x23],p[1]); send2(c,6,p[0],p[1]); break;
    case 0x0A: if(n<1) break; put(c,&s->mask,p[0]); send(c,0x0A,(uint8_t[]){p[0],0,0},3); break;
    case 0x0B:
        if(n<2) break;
        if(p[0]==3 && p[1]<=100) { put(c,&s->backlight,p[1]); send2(c,0x0B,4,p[1]); }
        else if(p[0]==5 && p[1]<4) { put(c,&s->gain,p[1]); send2(c,0x0B,6,p[1]); }
        break;
    case 0x0C: {
        if(n<2 || p[0]>15) break;
        uint8_t bit=(uint8_t)(1u<<p[0]%8), *b=&s->bits[p[0]/8];
        put(c,b,p[1] ? *b|bit : *b&(uint8_t)~bit); send2(c,0x0C,p[0],p[1]!=0); break;
    }
    case 0x0D:
        if(n>=6 && p[3]<24 && p[4]<60 && p[5]<60) {
            for(unsigned i=0;i<6;++i) c->rtc[i]=p[i];
            c->rtc_set=true; c->rtc_ms=0;
        }
        break;
    case 0x30:
        sound(c,0); break;
    case 0x32:
        for(;n>=2;n-=2,p+=2) if(p[0]<KEYS && p[1]<=6) { put(c,&s->mode[p[0]],p[1]); send2(c,0x33,p[0],p[1]); }
        break;
    case 0x35: if(n>=1) steering_store(c,p[0]); break;
    case 0x61:
        /* As the original: repeating the present protocol keeps the 7A option and gets no answer. */
        if(n<2 || (p[0]==s->protocol[0] && p[1]==s->protocol[1])) break;
        put(c,&s->protocol[0],p[0]); put(c,&s->protocol[1],p[1]);
        put(c,&s->can_opt,0);
        send(c,0x61,p,2); ev(c,0x7A,0); break;
    case 0x67:
        if(n<3 || !baud_ok(baud_of(p))) break;
        /* What is queued already leaves at the old speed, and what follows waits for the new one. */
        if(FEATURE_CAN && c->bus_probe_state==1) bus_probe_stop(c,0);
        enqueue_baud(c,baud_of(p));
        for(unsigned i=0;i<3;++i) put(c,&s->baud[i],p[i]);
        send(c,0x67,p,3); break;
    case 0x74:
        /* Stock keeps these in RAM. Sub-codes 1 and 2 carry seconds in a 16-bit value that it splits by 60. */
        if(n<3 || p[0]<1 || p[0]>8) break;
        c->media_raw[p[0]-1][0]=p[1]; c->media_raw[p[0]-1][1]=p[2];
        if(p[0]<=2) {
            unsigned v=(unsigned)p[1]<<8|p[2];
            c->media_time[p[0]-1][2]=(uint8_t)(v%60u); v/=60u;
            c->media_time[p[0]-1][1]=(uint8_t)(v%60u); v/=60u;
            c->media_time[p[0]-1][0]=(uint8_t)(v%60u);
        }
        break;
    case 0xE4:
        if(n<1 || p[0]<0xCC || p[0]>0xCF) break;
        {
            unsigned k=p[0]-0xCCu, len=n-1u<sizeof c->e4_arg[0] ? n-1u : sizeof c->e4_arg[0];
            for(unsigned i=0;i<len;++i) c->e4_arg[k][i]=p[1+i];
            c->e4_len[k]=(uint8_t)len;
        }
        break;
    case 0x76:
        /* Silent for a moment, unless the host wants silence anyway. */
        if(n<1) break;
        if(p[0]) quiet_for(c,QUIET_PULSE,(p[0]-1u)*100u+10u);
        else sound(c,0);
        break;
    case 0x7C: if(n>=1 && !s->policy.fan_on_c) c->out.fan=p[0] ? PIN_HIGH : PIN_LOW; break;
    case 0x7E:
        if(n<3) break;
        put(c,&s->threshold[0],p[1]); put(c,&s->threshold[1],p[2]);
        send(c,0x7E,(uint8_t[]){2,p[1],p[2]},3); break;
    case 0x7F: {
        if(n<2) break;
        unsigned minutes=(unsigned)p[0]<<8|p[1];
        /* With the ignition on: the delay for the next ignition-off only. Already off: suspend soon. */
        if(c->acc) c->off_limit=minutes ? (minutes>1440 ? 1440 : minutes)*60000u-2000u : default_off_limit(c);
        else if(!p[0]) c->off_limit=age(c,c->off_since)+T_OFF_SOON;
        break;
    }
    case 0xB6:
        if(n<4) break;
        if(!p[0]) for(unsigned i=1;i<4;++i) put(c,&s->tuple[i],p[i]);
        put(c,&s->tuple[0],p[0]); send(c,0xB5,s->tuple,4); break;
    case 0xC1: if(n>=1) panel_command(c,p[0]); break;
    case 0xC2: if(n>=1 && c->panel_learning) c->panel_pending=p[0]; break;
    case 0xC5: send(c,0xC5,(const uint8_t *)s->panel,sizeof s->panel); break;
    case 0xC6:
        if(n<1) break;                           /* What a short write leaves out reads as zero. */
        for(unsigned i=0;i<sizeof s->panel;++i) put(c,(uint8_t *)s->panel+i,(uint8_t)(i<n ? p[i] : 0));
        panel_list(c); break;
    case 0xE6: {                                 /* A screen position, sent on as infrared. */
        if(n<4 || c->soft) break;
        uint32_t x=(uint32_t)p[0]<<8|p[1], y=(uint32_t)p[2]<<8|p[3];
        if(x<=800 && y<=480 && (x>100 || y>100))
            ir_enqueue(c,0x55AAu|(y*5312u/10000u<<8|x*3187u/10000u)<<16);
        break;
    }
    case 0xE7: if(n>=2 && !p[1] && p[0]) { host_silence(c,false); ev0(c,5); } break;
    case 0xE9: bus_send(c,p,n); break;
    case 0xEB: if(n==2 && !p[0] && p[1]==1 && !veh_moving(c)) { log_event(c,EVT_BOOTLOADER,0); c->out.bootloader=true; } break;
    case 0xF0: send_health(c); break;            /* Extensions, not stock requests. */
    case 0xF1: policy_command(c,p,n); break;
    case 0xF2: send_diag(c); break;
    case 0xF3: send_blackbox(c,n==1 && p[0]==2); break;
    case 0xF4: maint_command(c,p,n); break;
    case 0xF5: if(FEATURE_CAN) can_command(c,p,n); break;
    case 0xF6: if(FEATURE_POWER) power_mgr_cmd(c,p,n); break;
    default: break;                              /* Listed in the specification. */
    }
}
/* Tries every start position, so a damaged header cannot hide a following frame. */
static void parse(Core *c) {
    unsigned at=0, end=c->rx_length;
    while(at<end) {
        unsigned skip=1, have=end-at;
        const uint8_t *r=c->rx+at;
        if(r[0]==0x88 && (have<2 || r[1]==0x55)) {
            if(have<4) break;
            unsigned length=(unsigned)r[2]<<8|r[3];
            if(length && length<=FRAME_MAX) {
                if(have<length+5) break;
                uint8_t check=0;
                for(unsigned i=2;i<length+4;++i) check^=r[i];
                if(check==r[length+4]) {
                    if(c->power>=PWR_RUN && c->power<PWR_SLEEP) alive(c);
                    command(c,r[4],r+5,length-1);
                    skip=length+5;
                } else ++c->bad_frames;
            } else ++c->bad_frames;
        }
        at+=skip;
    }
    /* Moved once: a shift for each byte skipped takes 12 ms after a damaged long frame. */
    if(at) for(unsigned i=at;i<end;++i) c->rx[i-at]=c->rx[i];
    c->rx_length=(uint16_t)(end-at);
}
void core_byte(Core *c, uint8_t value) {
    if(c->rx_length==sizeof c->rx) c->rx_length=0;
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
    for(unsigned i=at;i<c->bus_length;++i) c->bus_rx[i]=c->bus_rx[i+n];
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
    if(mode==2) return p[end]==sum;
    if(mode==3) return p[end]==xr;
    if(mode==4) return p[end]==(uint8_t)~sum;
    if(tl_default) return p[end]==(uint8_t)~sum || p[end]==sum;
    return p[end]==(uint8_t)(sum-1);
}
static int slcan_hex(uint8_t ch) {
    if(ch>='0' && ch<='9') return ch-'0';
    if(ch>='A' && ch<='F') return ch-'A'+10;
    if(ch>='a' && ch<='f') return ch-'a'+10;
    return -1;
}
/* Validates an ASCII SLCAN line ending in '\r'. Optionally extracts low ID byte + binary payload. */
static bool slcan_parse(const uint8_t *p, unsigned n, uint8_t *out_type, uint8_t *out_data, unsigned *out_len) {
    if(n<2 || p[n-1]!='\r') return false;
    uint8_t cmd=p[0];
    if(cmd=='t' || cmd=='T' || cmd=='r' || cmd=='R') {
        unsigned id_chars=(cmd=='t' || cmd=='r') ? 3u : 8u;
        if(n<id_chars+3u) return false;
        uint8_t low_id=0;
        for(unsigned i=1;i<=id_chars;++i) {
            int v=slcan_hex(p[i]);
            if(v<0) return false;
            low_id=(uint8_t)((low_id<<4)|(uint8_t)v);
        }
        int dlc=slcan_hex(p[1u+id_chars]);
        if(dlc<0 || dlc>8) return false;
        unsigned dbytes=(cmd=='t' || cmd=='T') ? (unsigned)dlc : 0u;
        if(n!=id_chars+3u+dbytes*2u) return false;
        for(unsigned i=0;i<dbytes;++i) {
            int hi=slcan_hex(p[id_chars+2u+i*2u]), lo=slcan_hex(p[id_chars+3u+i*2u]);
            if(hi<0 || lo<0) return false;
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
    if(prof==CAN_PROF_RAW || prof==CAN_PROF_SLCAN || prof==CAN_PROF_FD ||
       prof==CAN_PROF_STX_ETX || prof==CAN_PROF_BIN_CAN) return false;
    if(p[0]==0xFF || p[0]==0xF0 || p[0]==0xF3) return true;
    if(prof==CAN_PROF_2E || prof==CAN_PROF_5AA5 || prof==CAN_PROF_AA55_LT || prof==CAN_PROF_AA55_TL ||
       prof==CAN_PROF_55AA_LT || prof==CAN_PROF_55AA_TL || prof==CAN_PROF_A55A) {
        if(p[0]==0xF1 || p[0]==0xF2) return true;
        if(p[0]==0xFC && prof==CAN_PROF_2E) return true;
    } else if(prof==CAN_PROF_AUTO) {
        if(p[0]==0xFC && (c->bus_det_profile==CAN_PROF_2E || (have>=2 && p[1]==0x2E))) return true;
    }
    return false;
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
static const SyncPair bus_syncs[4]={
    {0x5A, 0xA5, CAN_PROF_5AA5, 0},
    {0xA5, 0x5A, CAN_PROF_A55A, 0},
    {0xAA, 0x55, CAN_PROF_AA55_LT, CAN_PROF_AA55_TL},
    {0x55, 0xAA, CAN_PROF_55AA_LT, CAN_PROF_55AA_TL},
};
static const SyncPair *bus_find_sync(uint8_t prof, const uint8_t *p, unsigned have) {
    for(unsigned i=0;i<4;++i) {
        const SyncPair *s=&bus_syncs[i];
        if(p[0]==s->s0 && (prof==CAN_PROF_AUTO || prof==s->lt || (s->tl && prof==s->tl)))
            return (have<2 || p[1]==s->s1) ? s : 0;
    }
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
    if(prof==CAN_PROF_SLCAN) {
        for(unsigned i=0;i<have;++i) if(p[i]=='\r') return i+1u;
        return have<sizeof c->bus_rx ? have+1u : 0;
    }
    if(prof==CAN_PROF_STX_ETX) {
        if(p[0]!=0x02) return 0;
        for(unsigned i=2;i<have;++i) if(p[i]==0x03) return i+1u;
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
    if(is_single_ack(c,p,have)) return 1;
    const SyncPair *sp=bus_find_sync(prof,p,have);
    if(p[0]==0x2E && (prof==CAN_PROF_AUTO || prof==CAN_PROF_2E)) {
        if(have<3) return have+1;
        want=p[2]+4u;
    } else if(sp) {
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
            if((prof==CAN_PROF_AUTO || mode==1) && (chk_match(0,p,1,w8-1,false) || chk_match(2,p,1,w8-1,false) ||
                chk_match(3,p,1,w8-1,false) || chk_match(4,p,1,w8-1,false))) return w8;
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
static bool bus_intact(const Core *c, const uint8_t *p, unsigned want) {
    uint8_t prof=can_cfg(c)->profile, mode=c->set.policy.bus_sum;
    if(prof==CAN_PROF_BIN_CAN) {
        return want>=9 && p[0]==0xAA && p[1]==0xFD && p[7]+9u==want && p[want-1]==crc8_smbus(p+2,want-3);
    }
    if(prof==CAN_PROF_SLCAN) return slcan_parse(p,want,0,0,0);
    if(prof==CAN_PROF_STX_ETX) {
        if(want<3 || p[0]!=0x02 || p[want-1]!=0x03) return false;
        if(mode==1) return true;
        return want>=4 && chk_match(mode,p,1,want-2,false);
    }
    if(p[0]==0x2E && want>=4) {
        uint8_t sum=0;
        for(unsigned i=1;i<want-1;++i) sum=(uint8_t)(sum+p[i]);
        return p[want-1]==(uint8_t)~sum;
    }
    const SyncPair *sp=want>=5 ? bus_find_sync(CAN_PROF_AUTO,p,want) : 0;
    if(sp) {
        bool is_tl=sp->tl && ((prof==sp->tl) ||
            (prof==CAN_PROF_AUTO && p[3]+5u==want && (p[2]+5u!=want || !chk_match(mode,p,2,want-1,false))));
        return chk_match(mode,p,2,want-1,is_tl);
    }
    if(prof==CAN_PROF_FD && p[0]>=0xFC && want>=4) {
        if(want==p[1]+2u) return fd_chk16(p,p[1]);
        return chk_match(mode,p,1,want-1,false);
    }
    return true;
}
/* Decode frame metadata (profile, type, payload ptr/len) for rules, filters, auto-ACK, and stats. */
static bool bus_decode_meta(const Core *c, const uint8_t *p, unsigned n, uint8_t *out_prof, uint8_t *out_type, const uint8_t **out_data, unsigned *out_len, uint8_t slcan_buf[8]) {
    uint8_t prof=can_cfg(c)->profile, mode=c->set.policy.bus_sum;
    if(prof==CAN_PROF_BIN_CAN && n>=9 && p[0]==0xAA && p[1]==0xFD && p[7]+9u==n) {
        *out_prof=CAN_PROF_BIN_CAN; *out_type=p[6]; *out_data=p+8; *out_len=p[7]; return true;
    }
    if(prof==CAN_PROF_SLCAN) {
        unsigned slen=0;
        uint8_t stype=0;
        if(!slcan_parse(p,n,&stype,slcan_buf,&slen)) return false;
        if(p[0]!='t' && p[0]!='T') return false;
        *out_prof=CAN_PROF_SLCAN; *out_type=stype; *out_data=slcan_buf; *out_len=slen; return true;
    }
    if(prof==CAN_PROF_STX_ETX && n>=3 && p[0]==0x02 && p[n-1]==0x03) {
        *out_prof=CAN_PROF_STX_ETX; *out_type=p[1]; *out_data=p+2;
        *out_len=(mode==1) ? n-3u : (n>=4 ? n-4u : 0u);
        return true;
    }
    if((prof==CAN_PROF_FD || prof==CAN_PROF_AUTO) && n>=4 && p[0]>=0xFC && (p[1]+1u==n || p[1]+2u==n)) {
        *out_prof=CAN_PROF_FD; *out_type=p[2]; *out_data=p+3; *out_len=p[1]+2u==n ? n-5u : n-4u; return true;
    }
    if(n>=4 && p[0]==0x2E && p[2]+4u==n) {
        *out_prof=CAN_PROF_2E; *out_type=p[1]; *out_data=p+3; *out_len=p[2]; return true;
    }
    const SyncPair *sp=n>=5 ? bus_find_sync(CAN_PROF_AUTO,p,n) : 0;
    if(sp) {
        bool try_tl=sp->tl && ((prof==sp->tl) ||
            (prof==CAN_PROF_AUTO && p[3]+5u==n && (p[2]+5u!=n || !chk_match(mode,p,2,n-1,false))));
        if(try_tl && p[3]+5u==n) { *out_prof=sp->tl; *out_type=p[2]; *out_data=p+4; *out_len=p[3]; return true; }
        if((!sp->tl || prof!=sp->tl) && p[2]+5u==n) { *out_prof=sp->lt; *out_type=p[3]; *out_data=p+4; *out_len=p[2]; return true; }
    }
    return false;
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
 * Returns: 0 = forward normally, 1 = forward high-priority, 2 = drop/suppress forwarding. */
static uint8_t bus_process_frame(Core *c, const uint8_t *p, unsigned n) {
    uint8_t prof=0, type=0, slcan_buf[8];
    const uint8_t *data=0;
    unsigned dlen=0;
    bool decoded=bus_decode_meta(c,p,n,&prof,&type,&data,&dlen,slcan_buf);
    bool crc_ok=decoded && bus_intact(c,p,n);
    ++c->bus_rx_frames;
    c->bus_last_len=(uint8_t)(n>255 ? 255 : n);
    for(unsigned i=0;i<8;++i) c->bus_last_frame[i]=i<n ? p[i] : 0;
    if(crc_ok) {
        ++c->bus_valid_frames;
        c->bus_last_valid=c->now;
        c->bus_det_profile=prof;
        c->bus_baud_mismatch=false;
    }
    bus_tap_emit(c,0,(uint8_t)(crc_ok ? 1u : 0u),p,n);
    /* Auto-ACK / Fallback-ACK for checksum-verified FYT CAN-box frames. */
    bool ack_prof=(prof==CAN_PROF_2E || prof==CAN_PROF_5AA5 || prof==CAN_PROF_AA55_LT ||
        prof==CAN_PROF_AA55_TL || prof==CAN_PROF_55AA_LT || prof==CAN_PROF_55AA_TL || prof==CAN_PROF_A55A);
    if(crc_ok && can_cfg(c)->auto_ack_ms && ack_prof) {
        if(can_cfg(c)->auto_ack_ms==1) {
            static const uint8_t ack=0xFF;
            bus_send_raw(c,&ack,1,false);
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
        if(FEATURE_CAN && c->bus_has_filters) for(unsigned i=0;i<CAN_FILTERS;++i) {
            const CanFilter *f=&can_cfg(c)->filters[i];
            if(!f->action || f->type!=type) continue;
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
        if(FEATURE_CAN && c->bus_has_rules) for(unsigned i=0;i<CAN_RULES;++i) {
            const CanRule *r=&can_cfg(c)->rules[i];
            if(!r->target || r->type!=type) continue;
            if(r->profile && r->profile!=prof) continue;
            if(r->offset>=dlen) continue;
            uint8_t val=r->mask ? (uint8_t)(data[r->offset]&r->mask) : data[r->offset];
            bool hit=(val==r->match);
            if(r->flags&2u) hit=!hit;
            switch(r->target) {
            case CAN_SIG_REVERSE: c->can_reverse=hit; c->can_rev_at=c->now; break;
            case CAN_SIG_ILLUM: c->can_night=hit; c->can_sig_at=c->now; break;
            case CAN_SIG_HANDBRAKE: c->can_handbrake_valid=true; c->can_handbrake=hit; c->can_hb_at=c->now; break;
            case CAN_SIG_DOOR_DRIVER:
                if(!c->can_door_prev && hit) power_mgr_on_door_change(c,true);
                c->can_door_prev=c->can_door_driver=hit; c->can_sig_at=c->now;
                break;
            case CAN_SIG_SWC: {
                /* For SWC: offset = key code byte, match = expected key code, arg = MCU key index (0..17).
                 * Next byte (offset+1) > 0 means pressed, 0 means released. A release sent as key code 0
                 * (or status 0 in the same frame type) also releases the active key. */
                if(val==r->match && r->offset+1u<dlen) {
                    bool down=data[r->offset+1u]!=0;
                    if(down) {
                        if(c->can_swc_key!=r->arg) {
                            c->can_swc_key=r->arg; c->can_swc_at=c->now; c->can_swc_latched=false;
                            beep(c); key_event(c,r->arg,false);
                        }
                    } else if(c->can_swc_key==r->arg) {
                        c->can_swc_key=NONE; c->can_swc_latched=false;
                    }
                    if(r->flags&1u) action=2;
                } else if(c->can_swc_key==r->arg && (val==0 || (r->offset+1u<dlen && data[r->offset+1u]==0))) {
                    c->can_swc_key=NONE; c->can_swc_latched=false;
                    if(r->flags&1u) action=2;
                }
                break;
            }
            case CAN_SIG_PDC:
                c->can_pdc_level=val; c->can_sig_at=c->now;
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
static unsigned bus_corrupt_len_pos(const Core *c, const uint8_t *p, unsigned have) {
    uint8_t prof=can_cfg(c)->profile;
    if(prof==CAN_PROF_RAW || prof==CAN_PROF_SLCAN || prof==CAN_PROF_STX_ETX || prof==CAN_PROF_BIN_CAN) return 0;
    for(unsigned i=1;i+4<=have;++i) {
        if(!bus_start_byte(p[i])) continue;
        unsigned w1=bus_expected(c,p+i,have-i);
        if(w1<4 || i+w1>have || !bus_intact(c,p+i,w1)) continue;
        if(checks_bus(c) && i+w1==have) return i;
        if(i+w1+4<=have) {
            unsigned j=i+w1;
            if(bus_start_byte(p[j])) {
                unsigned w2=bus_expected(c,p+j,have-j);
                if(w2>=4 && j+w2<=have && bus_intact(c,p+j,w2)) return i;
            }
        }
    }
    return 0;
}
static void bus_scan(Core *c) {
    for(;c->bus_length>c->bus_frame;c->bus_searched=0) {
        const uint8_t *p=c->bus_rx+c->bus_frame;
        unsigned have=c->bus_length-c->bus_frame, want=bus_expected(c,p,have);
        if(checks_bus(c) && ((want && have>=want && !bus_intact(c,p,want)) ||
            (!want && (bus_checked_start(c,p,have) || c->bus_resync)))) { bus_damaged(c); continue; }
        if(want>32 && have<want && have>=8) {
            unsigned at=0;
            if(c->bus_searched && c->bus_searched+1u==have) {
                bus_note_ends(c,p,have-4u);
                if(c->bus_end_bits[have/8u]>>have%8u&1u) at=bus_completed_pos(c,p,have);
            } else {
                fill(c->bus_end_bits,0,sizeof c->bus_end_bits);
                for(unsigned i=1;i+4u<=have;++i) bus_note_ends(c,p,i);
                at=bus_corrupt_len_pos(c,p,have);
            }
            c->bus_searched=(uint16_t)have;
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
        unsigned take=want ? want : have;
        c->bus_resync=false;
        uint8_t act=want>1 ? bus_process_frame(c,p,take) : 0;
        if(act==2) { bus_remove(c,c->bus_frame,take); continue; }
        c->bus_frame=(uint16_t)(c->bus_frame+take);
        if(act==1) bus_emit(c,c->bus_frame,true);
    }
    bus_release(c);
}
void core_bus(Core *c, uint8_t value) {
    ++c->bus_rx_bytes;
    c->bus_ever_rx=true;
    c->bus_last=c->bus_quiet_at=c->now;
    c->bus_lost=false;                           /* Here, because some profiles recognise no frames. */
    if(FEATURE_CAN && c->bus_lb_active) {
        static const uint8_t pat[4]={0xAA, 0x55, 0xF5, 0x09};
        if(value==pat[c->bus_lb_pos]) {
            if(++c->bus_lb_pos==sizeof pat) {
                c->bus_lb_active=false;
                send(c,0xF5,(uint8_t[]){9,0},2);
            }
        } else {
            c->bus_lb_active=false;
            send(c,0xF5,(uint8_t[]){9,2},2);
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
static void bus_timeout(Core *c) {
    uint32_t flush=bus_flush_ms(c);
    uint32_t check_flush=flush<60u ? 60u : flush;
    for(;c->bus_length>c->bus_frame;c->bus_searched=0) {
        const uint8_t *p=c->bus_rx+c->bus_frame;
        unsigned have=c->bus_length-c->bus_frame, want=bus_expected(c,p,have);
        uint32_t wait=(checks_bus(c) && want) ? check_flush : flush;
        if(age(c,want ? c->bus_last : c->bus_at)<wait) break;
        /* An isolated 8-bit FD frame whose checksum byte was small (<= max_hi) waited for a 16-bit low byte. */
        if(p[0]>=0xFC && (can_cfg(c)->profile==CAN_PROF_AUTO || can_cfg(c)->profile==CAN_PROF_FD) &&
           p[1]>=3 && have==p[1]+1u && (!checks_bus(c) || bus_intact(c,p,have))) {
            c->bus_resync=false;
            uint8_t act=bus_process_frame(c,p,have);
            if(act==2) { bus_remove(c,c->bus_frame,have); continue; }
            c->bus_frame=(uint16_t)(c->bus_frame+have);
            if(act==1) bus_emit(c,c->bus_frame,true);
            continue;
        }
        if(checks_bus(c) && (bus_checked_start(c,p,have) || c->bus_resync)) { bus_damaged(c); bus_scan(c); continue; }
        c->bus_frame=c->bus_length;
    }
    if(age(c,c->bus_last)>=(checks_bus(c) ? check_flush : flush)) c->bus_resync=false;
    bus_release(c);
}
/* Encode error class in top 2 bits (0=OVF, 1=ORE, 2=FE, 3=NE) + 6-bit saturated count (1..63).
 * Also log RX/TX drops (EVT_BUS_DROP) and damaged frames (EVT_BUS_BAD) once per drive/rearm. */
static void bus_report(Core *c) {
    const uint16_t now[4]={c->health.bus_ovf,c->health.bus_ore,c->health.bus_fe,c->health.bus_ne};
    static const uint8_t limit[4]={1,16,16,32};
    for(unsigned i=0;i<4 && !c->bus_fe_logged;++i) {
        unsigned more=(uint16_t)(now[i]-c->bus_base[i]);
        if(more<limit[i]) continue;
        c->bus_fe_logged=true;
        if(i==2 && !c->bus_valid_frames) {
            c->bus_baud_mismatch=true;
            if((can_cfg(c)->flags&CAN_FLAG_AUTO_BAUD) && c->bus_probe_state==0) bus_probe_start(c);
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
static void bus_rearm(Core *c) {
    c->bus_base[0]=c->health.bus_ovf; c->bus_base[1]=c->health.bus_ore;
    c->bus_base[2]=c->health.bus_fe;  c->bus_base[3]=c->health.bus_ne;
    c->bus_drop_base[0]=c->bus_rx_dropped; c->bus_drop_base[1]=c->bus_tx_dropped;
    c->bus_bad_base=c->bus_bad;
    c->bus_fe_logged=c->bus_drop_logged=c->bus_bad_logged=false;
}
static const uint32_t probe_bauds[]={38400u, 19200u, 57600u, 115200u, 230400u, 9600u};
static void bus_probe_next(Core *c) {
    c->bus_probe_baud=probe_bauds[c->bus_probe_idx];
    bus_probe_arm(c);
    enqueue_baud(c,c->bus_probe_baud);
    c->out.baud=c->bus_probe_baud;
}
static void bus_probe_start(Core *c) {
    c->bus_probe_saved_baud=baud_of(c->set.baud);
    c->bus_probe_idx=0; c->bus_probe_state=1;
    bus_probe_next(c);
}
static void bus_probe_stop(Core *c, uint8_t state) {
    c->bus_probe_state=state;
    if(state==2) {
        uint32_t b=c->bus_probe_baud;
        put(c,&c->set.baud[0],(uint8_t)(b>>16));
        put(c,&c->set.baud[1],(uint8_t)(b>>8));
        put(c,&c->set.baud[2],(uint8_t)b);
        c->bus_baud_mismatch=false;
        log_event(c,EVT_BUS_BAUD,(uint8_t)(b/1200u>255u ? 255u : b/1200u));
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
        static const uint8_t ack=0xFF;
        c->bus_ack_due=false;
        bus_send_raw(c,&ack,1,false);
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
                static const uint8_t init_2e[]={0x2E,0x81,0x01,0x01,0x7C};
                c->bus_reinit_at=c->now;
                bus_send_raw(c,init_2e,sizeof init_2e,false);
            }
        }
    }
    /* Boot-time PDC buzzer fallback while Android is not ready yet. */
    if((can_cfg(c)->flags&CAN_FLAG_PDC_BEEP) && !c->ready && c->power==PWR_RUN &&
       (c->reverse || c->can_reverse) && c->can_pdc_level) {
        uint32_t cadence=c->can_pdc_level>=4 ? 150u : c->can_pdc_level==3 ? 300u : c->can_pdc_level==2 ? 500u : 800u;
        if(age(c,c->can_pdc_at)>=cadence) { c->can_pdc_at=c->now; beep(c); }
    }
    /* F5 09 hardware loopback self-test timeout (50 ms). */
    if(FEATURE_CAN && c->bus_lb_active && age(c,c->bus_lb_at)>=50u) {
        c->bus_lb_active=false;
        send(c,0xF5,(uint8_t[]){9,1},2);
    }
    /* Auto-baud probe state machine: locks only on CRC-verified frames with 0 new FE. */
    if(FEATURE_CAN && c->bus_probe_state==1 && !c->baud_hold) {
        if(c->bus_valid_frames>c->bus_probe_valid0 && c->health.bus_fe==c->bus_probe_fe0) {
            bus_probe_stop(c,2);
        } else {
            if(!c->bus_probe_queried && age(c,c->bus_probe_at)>=150u && c->bus_valid_frames==c->bus_probe_valid0) {
                static const uint8_t init_2e[]={0x2E,0x81,0x01,0x01,0x7C};
                c->bus_probe_queried=true;
                bus_send_raw(c,init_2e,sizeof init_2e,false);
            }
            if(age(c,c->bus_probe_at)>=400u) {
                ++c->bus_probe_idx;
                if(c->bus_probe_idx>=sizeof probe_bauds/sizeof *probe_bauds) {
                    bus_probe_stop(c,3);
                } else bus_probe_next(c);
            }
        }
    }
}

/* -- Power ------------------------------------------------------------ */
/* The log's argument: 1 for on, otherwise why it went off. */
enum { AMP_HOST=0, AMP_ON=1, AMP_POWER=2 };
static void amp_drive(Core *c, bool on, uint8_t why) {
    c->amp_off_until=0; c->amp_off_host=false;
    if((c->out.amp==PIN_HIGH)==on) return;
    c->out.amp=on ? PIN_HIGH : PIN_LOW;
    if(on) { c->amp_on_at=c->now; c->warm=true; }
    else c->amp_off_at=c->now ? c->now : UINT32_MAX;
    log_event(c,EVT_AMP,on ? AMP_ON : why);
}
static bool running(const Core *c) { return c->power>=PWR_RUN && c->power<=PWR_SETTLE; }
static void rest(Core *c) {
    c->alive=c->ready=c->soft=c->reboot=c->learning=c->panel_learning=false;
    c->panel_host=c->cam_host=c->camera=c->crank_mute_logged=c->host_back=false;
    c->soft_at=0; c->temp_mute_until=0; c->amp_on_at=0; c->amp_off_until=0;
    c->muted=true; c->user_muted=c->mute_kept=c->lagging=c->resuming=false; c->mute_reason=0x41u; c->heartbeat=NONE;
    c->source=SOURCE_NONE; c->call=false; c->radio_at=c->idle_at=0; c->crank_at=0; c->crank_held=false;
    c->out.unmute=PIN_LOW; silence(c,QUIET_POWER); amp_off(c);
    c->warm=false; c->gain_from=c->gain_until=c->source_until=c->reverse_until=0; c->mute_more=0;
    if(c->out.amp!=PIN_RELEASED) amp_drive(c,false,AMP_POWER);
}
static void cut(Core *c, uint16_t wait) {
    rest(c);
    c->amp_explicit_off=false;         /* A suspended host keeps it, a restarted one asks again. */
    c->out.power_key=PIN_HIGH; c->out.camera=c->out.supply=c->out.host_power=PIN_LOW;
    c->power=PWR_OFF; c->since=c->now; c->wait=wait;
}
/* A clear bit 6 in the option mask selects full power-off instead of suspend. */
static bool suspends(const Core *c) { return c->set.mask&0x40; }
static void release(Core *c) {
    rest(c); c->panel_on=c->panel_ending=false; c->bus_ack_due=false;
    log_event(c,EVT_SLEEP,0);
    c->power=PWR_SLEEP; c->since=c->now;
    c->out.camera=c->out.panel=c->out.acc_out=c->out.fan=PIN_RELEASED;
    c->out.gain0=c->out.gain1=PIN_RELEASED;
    c->out.antenna=c->out.amp=PIN_RELEASED;
    c->out.host_power=PIN_LOW; c->out.sleep=true;
}
/* How long the amplifier outlives the sound when power is about to go. */
static uint32_t amp_hold(const Core *c, uint32_t least) {
    uint32_t lead=(uint32_t)c->set.policy.mute_lead_ds*100u, off=(uint32_t)c->set.policy.amp_off_ds*100u;
    if(off>lead) lead=off;
    return lead>least ? lead : least;
}
static void run(Core *c) {
    c->panel_wait=c->power==PWR_HOST && c->started ? T_PANEL_AGAIN : T_PANEL;
    c->power=PWR_RUN; c->since=c->alive_since=c->off_since=c->panel_at=c->now; c->alive=c->host_back=false;
    c->out.power_key=PIN_RELEASED; c->second_at=c->now;
}
static void deep(Core *c) {
    c->out.supply=c->out.power_key=PIN_LOW; c->power=PWR_DEEP;
}
static void awake(Core *c) {
    c->cycles=0; c->out.sleep=false; c->out.camera=PIN_HIGH; c->out.fan=PIN_HIGH; c->out.panel=c->out.acc_out=PIN_LOW;
    c->temp_seen=false; c->fan_auto=true;
    /* A door opened before sleep must not shorten a run that the vehicle bus starts. */
    c->off_limit=default_off_limit(c); c->pm.rap_door_triggered=false;
    log_event(c,EVT_WAKE,0);
    bus_rearm(c);
    c->out.antenna=c->out.amp=PIN_LOW;
}
/* The host resumes on a low pulse on its power key. */
static void wake(Core *c, uint16_t lead) {
    c->started=true;
    c->out.power_key=PIN_HIGH; c->power=PWR_WAKE; c->since=c->now; c->wait=lead;
}
APART static void power(Core *c) {
    switch(c->power) {
    case PWR_OFF:
        if(age(c,c->since)>=c->wait) { c->out.supply=PIN_HIGH; c->power=PWR_SUPPLY; c->since=c->now; }
        break;
    case PWR_SUPPLY:
        if(age(c,c->since)>=T_HOST) { c->out.host_power=PIN_HIGH; c->power=PWR_HOST; c->since=c->now; }
        break;
    case PWR_HOST: if(age(c,c->since)>=T_KEY) run(c); break;
    case PWR_RUN:
        if(!c->started && age(c,c->since)>=T_FIRST) {
            c->started=true; c->out.power_key=PIN_HIGH; ev0(c,0x61);
        }
        if(c->heartbeat!=NONE && age(c,c->heartbeat_at)>=c->heartbeat*1000u+T_BEAT) { c->heartbeat=NONE; ask_reboot(c); }
        uint32_t t_amp=amp_hold(c,0);
        if(c->reboot && age(c,c->reboot_at)>=(t_amp>T_SHUTDOWN ? t_amp : T_SHUTDOWN)) {
            panel_refresh(c); ev0(c,0);
            if(!c->panel_keep) { c->panel_on=false; c->out.panel=PIN_LOW; }
            cut(c,T_SUPPLY_CUT); break;
        }
        if(c->acc) {
            c->off_since=c->now;
            /* After an ignition return, sound waits for the host's next sign of life and for the panel. */
            if(c->resuming && c->host_back && settled(c)) { c->muted=c->resuming=false; lag(c); }
            if(c->resuming && age(c,c->alive_since)>=T_ALIVE) unmute(c);
            if(!c->alive && !c->low && age(c,c->alive_since)>=T_ALIVE && c->cycles<CYCLE_LIMIT && !c->steady) {
                ++c->cycles; log_event(c,EVT_HOST_RESTART,c->cycles); cut(c,T_SUPPLY_CUT);
            }
        } else if(age(c,c->off_since)==T_OFF_NOTICE && !power_rap_keep_on(c)) { antenna(c,false); ev0(c,0); }
        else if(age(c,c->off_since)>=c->off_limit || ((c->low || c->pm.low_batt_latched) && (power_cfg(c)->flags&PWR_FLAG_LOW_BATT_DEEP))) {
            /* If RAP kept audio/amp/panel live, mute first so PB13 never slams off while PB6 is high. */
            if(power_rap_keep_on(c) && c->out.amp==PIN_HIGH) {
                c->pm.rap_closing=true;
                c->out.unmute=PIN_LOW; silence(c,QUIET_POWER);
                break;
            }
            if(c->pm.rap_closing && c->out.amp==PIN_HIGH) break;
            c->pm.rap_active=false; c->pm.rap_closing=false;
            c->out.unmute=PIN_LOW; silence(c,QUIET_POWER);
            c->out.panel=PIN_LOW; c->panel_on=false; c->ready=false; c->heartbeat=NONE;
            c->out.acc_out=PIN_LOW; ev0(c,0); ev(c,0x89,0x53);
            amp_off(c); amp_drive(c,false,AMP_POWER); antenna(c,false);     /* No longer updated from here. */
            c->power=PWR_ASK; c->since=c->learn_at=c->now; c->learning=false;
        }
        break;
    case PWR_ASK:
        if(c->acc && !c->pm.low_batt_latched) { event(c,0xFC,0xCF,1); ev(c,0x89,0x54); wake(c,T_KEY_WARM); }
        else if(age(c,c->since)>=power_eff_suspend_limit_ms(c)) {
            /* A host that never answers must not keep the vehicle battery loaded. */
            power_mgr_on_suspend_fail(c);
            event(c,0xFC,0xCF,0); release(c); deep(c);
        } else if(age(c,c->learn_at)>=1000) { c->learn_at=c->now; ev(c,0x89,0x53); }
        break;
    case PWR_CONFIRM: case PWR_SETTLE:           /* Waiting for the host to agree, then to finish. */
        if(c->acc && !c->pm.low_batt_latched) wake(c,T_KEY_WARM);
        else if(age(c,c->since)>=(power_cfg(c)->suspend_timeout_s ? power_eff_suspend_limit_ms(c) : T_CONFIRM_LIMIT)) {
            power_mgr_on_suspend_fail(c);
            release(c); deep(c);
        } else if(age(c,c->learn_at)>=T_REMIND) {
            c->learn_at=c->now; ev(c,0x89,c->power==PWR_SETTLE ? 0x55 : 0x54);
        }
        break;
    case PWR_SUSPEND:                            /* The host is going down. Finish even if the ignition returns. */
        if(c->acc || age(c,c->since)>=(suspends(c) ? T_SUSPEND : T_SUSPEND_OFF)) {
            release(c);
            power_mgr_on_sleep_enter(c,SHUT_NONE);
            if(!c->acc && (power_cfg(c)->sleep_mode==SLEEP_MODE_IMMEDIATE || c->pm.low_batt_latched)) {
                deep(c);
                power_mgr_on_deep_enter(c,c->pm.low_batt_latched ? SHUT_LOW_BATT : SHUT_IMMEDIATE);
            }
        }
        break;
    case PWR_SLEEP: {
        bool can_wake=c->in.bus_wake && (can_cfg(c)->flags&CAN_FLAG_WAKE_EXTI) && power_mgr_can_wake_allowed(c);
        if(c->acc || can_wake) {
            power_mgr_on_wake(c,c->acc ? WAKE_IGNITION : WAKE_CAN_VALID);
            awake(c); wake(c,T_KEY_COLD);
        } else if(c->pm.low_batt_latched) {
            deep(c); power_mgr_on_deep_enter(c,c->pm.sleep_adc_fail_cnt ? SHUT_FAULT : SHUT_LOW_BATT);
        } else if(age(c,c->since)>=(suspends(c) ? c->pm.active_fast_sleep_ms : T_DEEP_OFF)) {
            uint8_t max_h=power_cfg(c)->max_park_h;
            uint8_t why=(max_h && c->pm.park_total_s>=(uint32_t)max_h*3600u) ? SHUT_MAX_PARK : SHUT_FAST_SLEEP_EXP;
            deep(c); power_mgr_on_deep_enter(c,why);
        }
        break;
    }
    case PWR_DEEP: {
        bool can_wake=c->in.bus_wake && (can_cfg(c)->flags&CAN_FLAG_WAKE_EXTI) && power_mgr_can_wake_allowed(c);
        if(c->acc || can_wake) {
            power_mgr_on_wake(c,c->acc ? WAKE_IGNITION : WAKE_CAN_VALID);
            awake(c); wake(c,100);
        }
        break;
    }
    case PWR_WAKE:
        if(age(c,c->since)==c->wait && c->out.supply==PIN_HIGH) c->out.power_key=PIN_LOW;
        if(age(c,c->since)==c->wait+100u) c->out.host_power=c->out.supply=PIN_HIGH;
        if(age(c,c->since)>=c->wait+(uint32_t)T_KEY_LOW) { run(c); c->out.power_key=PIN_HIGH; }
        break;
    }
}
static bool is_night(const Core *c) {
    if(c->light_filter.stable || c->can_night || (c->veh_host_flags&VEH_NIGHT)) return true;
    if(!c->rtc_set) return false;
    unsigned now=(unsigned)c->rtc[3]*60u+c->rtc[4];
    unsigned start=(unsigned)c->set.window[0]*60u+c->set.window[1];
    unsigned end=(unsigned)c->set.window[2]*60u+c->set.window[3];
    if(start==end) return false;
    return start<end ? (now>=start && now<end) : (now>=start || now<end);
}
static bool running_until(const Core *c, uint32_t *until) {
    if(*until && (int32_t)(c->now-*until)>=0) *until=0;
    return *until!=0;
}
/* A gain change can wait behind a mute. While the sound is off anyway it happens at once. */
static bool gain_step(Core *c) {
    uint8_t want=audio_gain(c);
    uint32_t wait=c->set.audio.gain_mute_10ms*10u;
    if(want==c->gain_now) c->gain_from=0;
    else if(!wait || c->power!=PWR_RUN) c->gain_now=want;
    else if(!c->gain_from && c->out.unmute==PIN_HIGH) c->gain_from=(c->now+wait)|1u;
    else if(!running_until(c,&c->gain_from)) { c->gain_now=want; c->gain_until=(c->now+wait)|1u; }
    bool settling=running_until(c,&c->gain_until);
    return c->gain_from || settling;
}
APART static void outputs(Core *c) {
    const Policy *pol=&c->set.policy;
    Outputs *out=&c->out;
    bool on=audio_up(c);
    uint32_t t_unmute=pol->unmute_lag_ds ? (uint32_t)pol->unmute_lag_ds*100u : T_UNMUTE;
    uint8_t s_low=power_eff_low_off(c);
    /* Held on a little, or a supply hovering at the threshold would chop the sound. */
    if(!(pol->flags&POLICY_CRANK_MUTE)) c->crank_held=false;
    else if(c->in.supply<=s_low) { c->crank_held=true; c->crank_at=c->now; }
    else if(c->crank_held && age(c,c->crank_at)>=T_CRANK_HOLD) c->crank_held=false;
    bool crank_mute=c->crank_held, gain_mute=gain_step(c);
    if(c->amp_off_at && !audio_amp_resting(c)) c->amp_off_at=0;
    if(c->power==PWR_RUN) {
        if(c->acc_pulse) { --c->acc_pulse; out->acc_out=PIN_LOW; }
        else if(c->acc && age(c,c->since)>=T_FIRST) out->acc_out=PIN_HIGH;
        bool rev_eff=audio_reverse(c);
        if(c->camera!=(rev_eff || c->cam_host)) { c->camera=!c->camera; panel_refresh(c); }
        out->camera=c->camera ? PIN_LOW : PIN_HIGH;
        bool temp_mute=running_until(c,&c->temp_mute_until);
        if(crank_mute && !c->crank_mute_logged) { c->crank_mute_logged=true; log_event(c,EVT_CRANK_MUTE,c->in.supply); }
        else if(!crank_mute) c->crank_mute_logged=false;
        /* Both automatic and saved requests start their single hold at the mute edge. */
        if(!on) amp_off(c);
        bool wish=c->amp_want || ((pol->flags&POLICY_AMP_ALWAYS_ON) && !c->amp_explicit_off
            && on && c->alive && c->amp_session && !c->amp_due);
        /* It starts only with the unit up, and not too soon after it stopped. */
        if(out->amp!=PIN_HIGH && (!on || !c->alive || !c->ready || c->amp_off_at)) wish=false;
        if(wish) amp_drive(c,true,0);
        else if(out->amp==PIN_HIGH) {
            bool lost=(!c->acc || c->low) && !c->reboot && !c->soft && !c->soft_at;
            uint32_t hold=on ? pol->amp_off_ds*100u : amp_hold(c,lost ? T_AMP_OFF : 0);
            /* A stop the host asked for must not cut short the lead that a shutdown needs. */
            if(!on && c->amp_off_host) {
                c->amp_off_host=false;
                if(hold && (int32_t)(c->now+hold-c->amp_off_until)>0) c->amp_off_until=(c->now+hold)|1u;
            }
            if(!c->amp_off_until && hold) { c->amp_off_until=(c->now+hold)|1u; c->amp_off_host=on; }
            else if(!c->amp_off_until || (int32_t)(c->now-c->amp_off_until)>=0) amp_drive(c,false,on ? AMP_HOST : AMP_POWER);
        }
        bool rev_mute=(pol->flags&POLICY_REV_MUTE) && rev_eff;
        /* The mute in reverse can outlast it a little. */
        if(rev_mute && c->set.audio.reverse_lag_ds) c->reverse_until=(c->now+c->set.audio.reverse_lag_ds*100u)|1u;
        bool rev_lag=running_until(c,&c->reverse_until) && !rev_mute;
        bool source_mute=running_until(c,&c->source_until);
        c->mute_more=(uint8_t)((gain_mute ? MORE_GAIN : 0)|(source_mute ? MORE_SOURCE : 0)|(rev_lag ? MORE_REVERSE_LAG : 0));
        bool amp_warming=pol->amp_on_ds && out->amp==PIN_HIGH && age(c,c->amp_on_at)<(uint32_t)pol->amp_on_ds*100u;
        bool amp_stopping=c->amp_off_until!=0;
        c->lagging=c->lagging && age(c,c->mute_at)<t_unmute;
        bool lag_mute=c->lagging;
        c->mute_reason=(uint8_t)((c->muted || c->user_muted ? 1 : 0)|(temp_mute ? 2 : 0)|(crank_mute ? 4 : 0)
            |(rev_mute || rev_lag ? 8 : 0)|(amp_warming ? 16 : 0)|(amp_stopping ? 32 : 0)
            |((!on || !c->alive) ? 64 : 0)|(lag_mute || gain_mute || source_mute ? 128 : 0));
        Pin sound=c->mute_reason==0 ? PIN_HIGH : PIN_LOW;
        if(sound!=out->unmute) { out->unmute=sound; log_event(c,EVT_MUTE,c->mute_reason); }
        if(c->radio_at && age(c,c->radio_at)>=T_RADIO) { c->radio_at=0; event(c,0xA1,2,0x5A); }
        if(!c->acc) c->idle_at=0;                /* It ends with the ignition. */
        if(c->idle_at && (int32_t)(c->now-c->idle_at)>=0) {
            c->idle_at=(c->idle_at+T_IDLE_NEXT)|1u; event(c,0xA1,0x50,5);
        }
        update_thermal_fan(c);
        /* It also stays lit until a shutdown the host asked for completes, and during active RAP. */
        bool lit=(c->acc || power_rap_keep_on(c)) && !c->low && (c->panel_keep ? c->panel_on || !c->soft : !c->soft);
        bool show=lit && (c->panel_keep || (c->ready ? c->panel_host : !c->reverse));
        /* The panel goes off a little after the ignition, even if the ignition returns meanwhile. */
        bool ending=c->panel_ending && !c->reverse && !c->soft && (!c->low || c->panel_low) && !c->reboot && !c->soft_at;
        if(ending) show=age(c,c->panel_end)<T_PANEL_OFF;
        if(!show) c->panel_at=c->now;
        bool panel_on=show && (c->panel_on || (c->ready && c->panel_host) || age(c,c->panel_at)>=c->panel_wait);
        if(panel_on!=c->panel_on) {
            c->panel_on=panel_on;
            if(!c->ready) {
                if(panel_on) { ev0(c,1); ev0(c,0x21); event(c,1,0x21,1); ev(c,5,0xF2); antenna(c,true); }
                else c->panel_ending=false;
                send_reverse(c);
            } else if(!panel_on) {
                c->panel_ending=false;
            }
        }
        out->panel=panel_on ? PIN_HIGH : PIN_LOW;
    }
    /* At the first sign that power is going, before the filters agree (unless RAP keeps audio live). */
    if((!c->in.acc && !power_rap_keep_on(c)) || (c->in.supply<=s_low && age(c,c->low_since)>=T_GLITCH) || c->soft) { silence(c,QUIET_POWER); c->dipped=true; }
    /* A dip too short to count as a loss of power must not leave the sound off. */
    else if(c->silent && c->dipped && c->ready && !c->sound_due && !c->host_silent && !c->muted) { c->quiet_why=QUIET_DIP; sound(c,T_SOUND_BACK); }
    if(c->sound_due && c->ready && !c->host_silent && (int32_t)(c->now-c->sound_at)>=0) { c->silent=c->sound_due=c->dipped=false; }
    if(c->amp_due && age(c,c->amp_at)>=audio_amp_delay(c)) { c->amp_due=false; c->amp_want=line(c,LINE_AMP); }
    /* The pin serves the debug port until then. Asleep it rests low, as in the original. */
    /* Observed: it does not start while the panel is going off. */
    if(c->lost_at && (int32_t)(c->now-c->lost_at)>=T_PANEL_OFF) c->lost_at=0;
    bool first=out->mute==PIN_RELEASED && c->now>=T_MUTE_PIN && c->power==PWR_RUN && !c->lost_at;
    /* As in the original it starts out silent, whatever came before, until the next thing that lifts it. */
    if(first) { if(!c->silent || c->quiet_why==QUIET_POWER) c->quiet_why=QUIET_START; c->silent=true; }
    if(first || out->mute!=PIN_RELEASED)
        out->mute=c->silent && !out->sleep ? PIN_HIGH : PIN_LOW;
    if(!out->sleep) {
        out->gain0=c->gain_now&1 ? PIN_HIGH : PIN_LOW;
        out->gain1=c->gain_now&2 ? PIN_HIGH : PIN_LOW;
    }
    uint8_t target=c->set.backlight;
    if(pol->night_floor && is_night(c) && target<pol->night_floor) target=pol->night_floor;
    if(pol->fade_ms_10) {
        if(c->bl_shown!=target && age(c,c->bl_at)>=(uint32_t)pol->fade_ms_10*10u) {
            c->bl_at=c->now;
            c->bl_shown=(uint8_t)(c->bl_shown<target ? c->bl_shown+1 : c->bl_shown-1);
        }
    } else c->bl_shown=target;
    if(pol->flags&POLICY_GAMMA) {
        uint8_t g=(uint8_t)((uint32_t)c->bl_shown*c->bl_shown/100u);
        out->backlight=c->bl_shown && !g ? 1 : g;
    } else out->backlight=c->bl_shown;
    if(FEATURE_CAN && c->bus_probe_state==1) out->baud=c->bus_probe_baud;
    else if(c->baud_hold && c->baud_q_tail!=c->baud_q_head) out->baud=c->baud_next[c->baud_q_tail];
    else out->baud=baud_of(c->set.baud);
    out->bus_uart_mode=can_cfg(c)->uart_mode;
    out->bus_pa14_low_sleep=(can_cfg(c)->flags&CAN_FLAG_PA14_LOW_SLEEP)!=0;
    out->bus_wake_exti=(can_cfg(c)->flags&CAN_FLAG_WAKE_EXTI)!=0;
    if(!out->infrared && c->ir_tail!=c->ir_head) {
        out->infrared=c->ir_q[c->ir_tail];
        c->ir_tail=(uint8_t)((c->ir_tail+1u)&3u);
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
    if(age(c,c->color_at)>=T_COLOR) {
        c->color_at=c->now;
        if(++c->color_step>=STEPS) { c->color_step=0; c->color_phase=c->color_phase%4+1; }
    }
    for(unsigned i=0;i<3;++i) {
        uint8_t up=(uint8_t)(4+2*c->color_step);
        const uint8_t level[4]={up,(uint8_t)(254-2*c->color_step),8,250};
        c->out.color[i]=level[phases[c->color_phase][i]];
    }
    if(!c->color_phase) c->out.color[1]=0;
}
/* The time of day, counted in every power state. */
static void clock_tick(Core *c) {
    if(!c->rtc_set || ++c->rtc_ms<1000) return;
    c->rtc_ms=0;
    if(++c->rtc[5]<60) return;
    c->rtc[5]=0;
    if(++c->rtc[4]>=60) { c->rtc[4]=0; if(++c->rtc[3]>=24) c->rtc[3]=0; }
}
/* Two thresholds, so that noise at one level cannot make the night settings flicker. */
static void headlight(Core *c) {
    uint8_t dark=c->in.light<LIGHT_NIGHT ? 1 : c->in.light>LIGHT_DAY ? 0 : c->light_filter.stable;
    (void)settle(&c->light_filter,dark,T_LIGHT);
}
/* Ages of long-idle times are held below the wrap of the millisecond counter (49.7 days). */
APART static void hold_ages(Core *c) {
    static const uint16_t offsets[]={
        offsetof(Core,since), offsetof(Core,off_since), offsetof(Core,low_since), offsetof(Core,low_at),
        offsetof(Core,ok_since), offsetof(Core,alive_since), offsetof(Core,mute_at), offsetof(Core,amp_at),
        offsetof(Core,amp_on_at), offsetof(Core,crank_at), offsetof(Core,panel_at), offsetof(Core,heartbeat_at),
        offsetof(Core,color_at), offsetof(Core,temp_at), offsetof(Core,bl_at), offsetof(Core,last_key_at),
        offsetof(Core,saved_at), offsetof(Core,learn_at), offsetof(Core,bus_at), offsetof(Core,bus_last),
        offsetof(Core,bus_last_valid), offsetof(Core,bus_reinit_at), offsetof(Core,veh_host_at),
        offsetof(Core,can_swc_at), offsetof(Core,can_pdc_at), offsetof(Core,can_rev_at),
        offsetof(Core,can_hb_at), offsetof(Core,can_sig_at), offsetof(Core,reverse_at), offsetof(Core,reverse_since),
        offsetof(Core,pm.trend_at)
    };
    uint8_t *base=(uint8_t *)c;
    for(unsigned i=0;i<sizeof offsets/sizeof *offsets;++i) {
        uint32_t *t=(uint32_t *)(void *)(base+offsets[i]);
        if(age(c,*t)>0x40000000u) *t=c->now-0x40000000u;
    }
}
static void every_second(Core *c) {
    uint8_t slot=c->seconds++%3;
    ev(c,0x17,0);
    if(!c->ready) send(c,0x0A,(uint8_t[]){c->set.mask,0,0},3);
    if(c->acc) ev0(c,0x31);
    else { ev0(c,0x20); ev0(c,0x22); ev0(c,0x32); }
    if(!c->acc || c->low || c->soft) ev(c,0x88,0);
    else if(c->ready ? !slot : c->panel_on) { ev0(c,1); if(!c->ready) ev0(c,0x21); }
    if(slot==0) ev(c,6,brake_state(c));
    if(slot==2) { ev(c,5,0xF2); ev(c,0xD1,c->in.supply); ev(c,0xD2,c->in.light); }
}
APART static void input_changes(Core *c) {
    const Policy *pol=&c->set.policy;
    if(c->now>=3000u) c->started_long=true;
    if((pol->flags&POLICY_HW_RECOVERY) && !c->started_long) {
        if(c->in.panel[0]<0x40 && c->in.panel[1]<0x40) {
            if(!c->chord_since) c->chord_since=c->now;
            else if(age(c,c->chord_since)>=1500u) { log_event(c,EVT_BOOTLOADER,1); c->out.bootloader=true; }
        } else c->chord_since=0;
    }
    if(settle(&c->acc_filter,c->in.acc,c->in.acc ? T_ACC : T_ACC_LOST)) {
        uint32_t gone=age(c,c->off_since);
        bool brief=c->acc_filter.stable && gone<T_PANEL_OFF;
        c->acc=c->acc_filter.stable;
        c->alive_since=c->off_since=c->panel_at=c->now;
        c->cycles=0; c->panel_wait=T_PANEL_AGAIN;
        /* A dark panel first sits out the time the ignition should have been off. */
        if(brief && !c->panel_ending) c->panel_wait=(uint16_t)(T_PANEL_AGAIN+T_PANEL_OFF-gone);
        if(c->acc) { c->soft=false; c->soft_at=0; c->off_limit=default_off_limit(c); log_event(c,EVT_ACC_ON,0); }
        else {
            log_event(c,EVT_ACC_OFF,0); can_edges_clear(c);
            if(c->panel_on && !c->panel_ending && !power_rap_keep_on(c)) { c->panel_ending=true; c->panel_low=false; c->panel_end=c->now; }
            if(!power_rap_keep_on(c)) { c->ready=false; c->heartbeat=NONE; }
        }
        power_mgr_on_acc_change(c,c->acc);
        if(running(c)) ev0(c,c->acc ? 0x31 : 0x32);
        if(!c->acc) { if(!power_rap_keep_on(c)) { c->lost_at=c->now|1u; drop_user_mute(c); } }
        else if(c->alive) { c->muted=c->resuming=true; c->host_back=brief; }
    }
    if(settle(&c->reverse_filter,c->in.reverse,T_REVERSE)) {
        c->reverse=c->reverse_filter.stable;
        c->reverse_left=10; c->reverse_at=c->now;
        if(c->reverse!=c->reverse_shown) { c->reverse_due=true; c->reverse_since=c->now; }
        if(c->power==PWR_RUN) send_reverse(c);
        sound(c,T_SOUND_REVERSE);
        /* The user's mute gives way to parking tones and returns afterwards. */
        if(c->reverse && c->user_muted && !(pol->flags&POLICY_REV_MUTE)) {
            user_mute(c,false); c->mute_kept=true; ev0(c,3);
        } else if(!c->reverse && c->mute_kept) {
            user_mute(c,true); if(c->power==PWR_RUN) ev0(c,2);
        }
    } else if(c->reverse_left && age(c,c->reverse_at)>=100) {
        if(!c->reverse) --c->reverse_left;       /* Repeated for as long as it lasts, and ten times after. */
        c->reverse_at=c->now;
        if(c->power==PWR_RUN) send_reverse(c);
    }
    /* Reports whatever holds once the delay is over, even if that is what the host was last told. */
    if(c->reverse_due && age(c,c->reverse_since)>=T_REVERSE_SHOWN) {
        c->reverse_due=false; c->reverse_shown=c->reverse;
        if(c->power==PWR_RUN) { if(!c->reverse && c->call) ev0(c,0x10); else ev(c,4,c->reverse ? 6 : c->source); }
    }
    if(settle(&c->brake_filter,c->in.handbrake,T_BRAKE)) {
        c->handbrake=c->brake_filter.stable;
        if(c->power==PWR_RUN && line(c,LINE_HANDBRAKE)) ev(c,6,brake_state(c));
    }
    uint8_t s_low=power_eff_low_off(c);
    uint8_t s_ok=power_eff_low_on(c);
    uint32_t t_low=power_eff_crank_ms(c);
    uint32_t t_ok=power_eff_recover_ms(c);
    /* Once low, this stays put until the supply counts as recovered. */
    /* Asleep the last reading is only repeated. It cannot end a low supply, and where samples are
     * taken in sleep it cannot start one either: power_mgr_tick counts those. */
    if((c->in.supply>s_low && !c->low) || (c->out.sleep && power_eff_sleep_adc_s(c))) c->low_since=c->now;
    if(c->in.supply<s_ok || c->out.sleep) c->ok_since=c->now;
    if(!c->low && age(c,c->low_since)>=t_low) {
        if(c->panel_on && c->ready && !c->panel_ending) { c->panel_ending=c->panel_low=true; c->panel_end=c->now; }
        c->low=true; c->low_at=c->now; c->ready=false; c->lost_at=c->now|1u; drop_user_mute(c); log_event(c,EVT_LOW_VOLT,c->in.supply);
    }
    if(c->low && c->in.supply<=s_low && age(c,c->low_at)==T_OFF_NOTICE && running(c)) { antenna(c,false); ev0(c,0); }
    if(c->low && age(c,c->ok_since)>=t_ok && age(c,c->low_at)>=T_LOW_LEAST+t_ok) {
        c->low=false; c->alive_since=c->now; lag(c); c->panel_at=c->now-c->panel_wait;
    }
    if(c->soft_at && age(c,c->soft_at)>=T_SHUTDOWN) {
        c->soft=true; c->soft_at=0; c->ready=false;
        panel_refresh(c); ev(c,0x88,0); ev0(c,0);
    }
}
bool core_can_save(const Core *c) { return !c->low && c->in.supply>power_eff_low_off(c); }
APART void core_init(Core *c, const Settings *settings, const char *version) {
    /* Zero Core without copying 372 B of Settings onto the stack; settings may alias c->set. */
    bool ok=settings && settings_valid(settings);
    if(settings==&c->set) {
        uint8_t *raw=(uint8_t *)c;
        fill(raw,0,offsetof(Core,set));
        fill(raw+offsetof(Core,set)+sizeof c->set,0,sizeof *c-offsetof(Core,set)-sizeof c->set);
        if(!ok) settings_default(&c->set);
    } else {
        fill((uint8_t *)c,0,sizeof *c);        /* A literal would need a second Core on the stack. */
        if(ok) c->set=*settings; else settings_default(&c->set);
    }
    build_version=version; c->source=SOURCE_NONE; c->gain_now=c->set.gain;
    c->beep_off=(c->set.audio.flags&AUDIO_KEEP_BEEP) && (c->set.audio.flags&AUDIO_BEEP_IS_OFF);
    c->audio.supply_min=c->audio.supply_amp=NONE;
    c->off_limit=default_off_limit(c); c->heartbeat=NONE;
    c->panel_pending=c->panel_down=c->press.key=c->last_key=c->can_swc_key=NONE;
    c->bl_shown=c->set.backlight;
    c->steer_filter=(Debounce){NONE,NONE,0};
    for(unsigned r=0;r<PANEL_ROWS;++r) c->panel_filter[r]=(Debounce){IDLE,IDLE,0};
    c->out.fan=PIN_HIGH; c->out.mute=PIN_RELEASED; c->fan_auto=true;
    c->out.panel=c->out.acc_out=PIN_LOW;
    bus_update_flags(c);
    power_mgr_init(c);

    cut(c,T_SUPPLY_COLD);
}
void core_tick(Core *c, const Inputs *in) {
    if(!c->booted) { log_event(c,EVT_BOOT,c->health.reset_cause); c->booted=true; }
    ++c->now; c->in=*in;
    if(c->rx_length && age(c,c->rx_at)>=T_FRAME) {
        /* Give up on an unfinished frame, but keep whatever follows its first byte. */
        ++c->bad_frames; --c->rx_length;
        for(unsigned i=0;i<c->rx_length;++i) c->rx[i]=c->rx[i+1];
        c->rx_at=c->now; parse(c);
    }
    if(!(c->now&0xFFFFFu)) hold_ages(c);
    clock_tick(c);
    headlight(c);
    input_changes(c);
    power(c);
    outputs(c);
    color(c);
    if(c->power==PWR_RUN) {
        if(c->last_key!=NONE && age(c,c->last_key_at)>(uint32_t)c->set.policy.dblclick_ds*100u) flush_click(c);
        steering(c); panel_keys(c); knob(c);
        if(age(c,c->second_at)>=1000) { c->second_at+=1000; every_second(c); }
    } else { c->click_pending=false; c->last_key=NONE; c->press=(Press){.key=NONE}; c->panel_down=NONE; }
    bus_timeout(c);
    bus_report(c);
    bus_service(c);
    beep_tick(c);
    power_mgr_tick(c);
    c->out.sleep_adc_s=power_eff_sleep_adc_s(c);
    audio_record(c);
    /* Save once edits stop, and before power can be removed. */
    c->out.save=false;
    /* Never write flash while the supply is failing. */
    /* Edits that keep coming are written at most every T_SAVE_GAP while driving, and so is a page that
     * keeps failing. With the ignition off or the host going down they are written at once. */
    bool parked=c->power!=PWR_RUN || (!c->acc && c->started_long);
    bool failing=c->save_failures>SAVE_RETRIES;
    uint32_t gap=c->save_failures ? (failing ? T_SAVE_GAP : T_SAVE) : (!parked && c->saved ? T_SAVE_GAP : 0);
    if(c->dirty && core_can_save(c) && (!gap || age(c,c->saved_at)>=gap) && (age(c,c->dirty_at)>=T_SAVE || c->power!=PWR_RUN)) {
        c->dirty=false; c->out.save=true; c->save_outstanding=true;
    }
}
