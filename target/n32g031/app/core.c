#include "core.h"

enum { NONE = 0xFF, IDLE = 0xFF };
/* Milliseconds. Values marked (observed) were measured by running the original
 * firmware as a black box in the machine model. */
enum {
    T_ACC = 20, T_ACC_LOST = 500, T_REVERSE = 5,
    T_REVERSE_SHOWN = 2500, T_SPARE = 10055, T_SPARE_REVERSE = 900,             /* observed */
    T_SUPPLY_COLD = 200, T_SUPPLY_CUT = 5000, T_HOST = 1000, T_KEY = 800,       /* observed */
    T_ALIVE = 7100, CYCLE_LIMIT = 10,                                           /* observed */
    T_ACC_OFF = 30000, T_OFF_SOON = 1400, T_ASK_LIMIT = 120000, T_REMIND = 3000,                    /* observed */
    T_CONFIRM_LIMIT = 125000, T_SUSPEND = 5100, T_SUSPEND_OFF = 100,            /* observed */
    T_DEEP_OFF = 11850, T_FIRST = 85, T_OFF_NOTICE = 3090,                                          /* observed */
    T_DEEP = 120000, T_KEY_COLD = 250, T_KEY_WARM = 2250, T_KEY_LOW = 300,      /* observed */
    T_UNMUTE = 900, T_TEMP_MUTE = 2900, T_PANEL = 880, T_PANEL_AGAIN = 1230, T_PANEL_OFF = 1100, T_SHUTDOWN = 1000, T_BEEP = 60,              /* observed */
    T_BEAT = 500, T_COLOR = 100,                                                /* observed */
    T_STEER = 30, T_PANEL_KEY = 25, T_LOW = 500, T_OK = 1200,
    T_SAVE = 2000, T_BUS_FLUSH = 6, BUS_BATCH = 21, BUS_BACKLOG = 128, BUS_TX_LIMIT = 640, T_FRAME = 100,
    SUPPLY_LOW = 64, SUPPLY_OK = 70
};
static const char *build_version;

static uint32_t age(const Core *c, uint32_t since) { return c->now - since; }
static void fill(uint8_t *to, uint8_t value, unsigned count) { while(count--) *to++=value; }
static uint8_t apart(uint8_t a, uint8_t b) { return a>b ? a-b : b-a; }

void policy_default(Policy *p) {
    *p=(Policy){.rgb={NONE,NONE,NONE}};
}
void settings_default(Settings *s) {
    static const uint8_t window[4]={19,0,7,0};
    *s=(Settings){.mask=0x40, .bits={0,0x20}, .backlight=50, .tuple={2,0,0,255}, .baud={0,0x96,0}};
    fill((uint8_t *)s->steering,NONE,sizeof s->steering);
    fill((uint8_t *)s->panel,NONE,sizeof s->panel);
    for(unsigned i=0;i<4;++i) s->window[i]=window[i];
    policy_default(&s->policy);
}
static uint32_t baud_of(const uint8_t *b) { return (uint32_t)b[0]<<16|(uint32_t)b[1]<<8|b[2]; }
static bool baud_ok(uint32_t baud) { return baud>=1200 && baud<=230400; }
bool settings_valid(const Settings *s) {
    if(s->backlight>100 || s->gain>3 || !baud_ok(baud_of(s->baud))) return false;
    if(s->window[0]>23 || s->window[2]>23 || s->window[1]>59 || s->window[3]>59) return false;
    for(unsigned i=0;i<KEYS;++i) if(s->mode[i]>6) return false;
    if(s->policy.night_floor>100 || s->policy.rgb_night_pct>100) return false;
    if(s->policy.fan_on_c && s->policy.fan_off_c>s->policy.fan_on_c) return false;
    uint8_t lo=s->policy.low_off ? s->policy.low_off : SUPPLY_LOW;
    uint8_t hi=s->policy.low_on ? s->policy.low_on : SUPPLY_OK;
    if(lo>hi) return false;
    if(s->policy.flags & ~(POLICY_GAMMA|POLICY_CRANK_MUTE|POLICY_HW_RECOVERY|POLICY_BUS_CHECK|POLICY_AMP_ALWAYS_ON|POLICY_REV_MUTE)) return false;
    if(s->policy.amp_on_ds>50 || s->policy.amp_off_ds>50 || s->policy.temp_mute_ds>100 || s->policy.beep_ms_10>50) return false;
    return true;
}
static void log_event(Core *c, uint8_t code, uint8_t arg) {
    uint32_t up=c->now/1000;
    c->events[c->event_head]=(EventLog){(uint16_t)(up>UINT16_MAX ? UINT16_MAX : up), code, arg};
    c->event_head=(uint8_t)((c->event_head+1)%EVENTS_MAX);
    if(c->event_count<EVENTS_MAX) ++c->event_count;
}
static uint32_t default_off_limit(const Core *c) {
    return c->set.policy.acc_grace_s ? (uint32_t)c->set.policy.acc_grace_s*1000u : T_ACC_OFF;
}

/* A frame that does not fit is dropped whole and counted. */
static void send(Core *c, uint8_t op, const uint8_t *data, unsigned length) {
    unsigned used=(uint16_t)(c->tx_head-c->tx_tail), total=length+6, body=length+1;
    if(TX_SIZE-used<total) { ++c->dropped; return; }
    uint8_t check=(uint8_t)(body>>8^body^op);
#define PUT(v) c->tx[c->tx_head++%TX_SIZE]=(uint8_t)(v)
    PUT(0x88); PUT(0x55); PUT(body>>8); PUT(body); PUT(op);
    for(unsigned i=0;i<length;++i) { PUT(data[i]); check^=data[i]; }
    PUT(check);
#undef PUT
}
static void send1(Core *c, uint8_t op, uint8_t a) { send(c,op,&a,1); }
static void send2(Core *c, uint8_t op, uint8_t a, uint8_t b) { send(c,op,(uint8_t[]){a,b},2); }
static void event(Core *c, uint8_t a, uint8_t b, uint8_t d) { send(c,1,(uint8_t[]){a,b,d},3); }
static void send_text(Core *c, uint8_t op, const char *text) {
    unsigned length=0;
    while(length<64 && text[length]) ++length;
    send(c,op,(const uint8_t *)text,length);
}
int core_host_tx(Core *c) { return c->tx_head==c->tx_tail ? -1 : c->tx[c->tx_tail++%TX_SIZE]; }
bool core_baud_due(const Core *c) { return !c->baud_hold || c->bus_tail==c->baud_mark; }
int core_bus_tx(Core *c) {
    if(c->bus_head==c->bus_tail || (c->baud_hold && c->bus_tail==c->baud_mark)) return -1;
    ++c->bus_sent;
    return c->bus_tx[c->bus_tail++&(BUS_SIZE-1)];
}

static void changed(Core *c) { c->dirty=true; c->dirty_at=c->now; }
static void put(Core *c, uint8_t *field, uint8_t value) {
    if(*field!=value) { *field=value; changed(c); }
}
static void beep(Core *c) {
    event(c,0,0x31,0);
    if(!c->beep_off && !c->muted && !c->low && !c->soft) {
        uint32_t dur=c->set.policy.beep_ms_10 ? (uint32_t)c->set.policy.beep_ms_10*10u : T_BEEP;
        c->beep_until=c->now+dur; c->out.beep=true;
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
static void steering_store(Core *c, uint8_t key) {
    if(!c->learning || key>=KEYS || idle(c,c->in.steering)) return;
    for(unsigned i=0;i<CHANNELS;++i) put(c,&c->set.steering[key][i],c->in.steering[i]);
    send2(c,0x36,key,level_of(c->set.steering[key]));
}
static void key_event(Core *c, uint8_t key, bool is_long) {
    if(!is_long && c->set.policy.dblclick_ds) {
        if(c->last_key==key && age(c,c->last_key_at)<=(uint32_t)c->set.policy.dblclick_ds*100u) {
            c->last_key=NONE;
            send2(c,0x34,key,3);
            return;
        }
        c->last_key=key; c->last_key_at=c->now;
    }
    send2(c,0x34,key,is_long ? 2 : 1);
}
static void key_released(Core *c) {
    if(c->press.key!=NONE && !c->press.sent && c->set.mode[c->press.key]>=2) {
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
        p->sent=true; p->held=0; beep(c); key_event(c,p->key,false);
    } else if(mode==1 && p->held>=(p->repeats ? 100 : 500)) {
        p->held=0;
        if(!(p->repeats&1)) beep(c);
        p->repeats=p->repeats==2 ? 1 : p->repeats+1;
        key_event(c,p->key,true);
    } else if(mode>=2 && !p->sent && p->held>=limit[mode]) {
        p->sent=true; beep(c); key_event(c,p->key,true);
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
        event(c,0,0x21,(at==2)==(was==1) ? 7 : 8);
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
static void send_reverse(Core *c) { event(c,0,0x23,c->reverse ? 3 : 2); }
static void announce(Core *c) {
    const Settings *s=&c->set;
    uint8_t modes[2*KEYS];
    c->ready=true;
    event(c,1,0x21,1); event(c,0,5,0xF2); event(c,0,0x11,0xDD); event(c,0,0x96,c->panel_host ? 1 : 0);
    send(c,0x0A,(uint8_t[]){s->mask,0,0},3);
    send_bits(c);
    send_text(c,0xE0,build_version);
    send(c,0xB5,s->tuple,4);
    send(c,0x7E,(uint8_t[]){2,s->threshold[0],s->threshold[1]},3);
    event(c,0,0,0x70);
    send(c,0x61,s->protocol,2);
    event(c,0,0x7A,s->can_opt);
    send(c,0x67,s->baud,3);
    event(c,0,0x15,0x0E); event(c,0,4,0x0E); event(c,0,0,1); event(c,0,0,5);
    event(c,0,0x22,0); event(c,0,0x24,0); event(c,0,0x62,c->ant_on ? 1 : 0); event(c,0,5,0xF2);
    event(c,0,0x30,c->beep_off ? 0 : 1); event(c,0,0x56,c->amp_on ? 1 : 0);
    send_text(c,0xEF,"_ivd");
    send1(c,0xC0,1);
    send2(c,0x0B,4,s->backlight); send2(c,0x0B,6,s->gain);
    for(uint8_t i=0;i<KEYS;++i) { modes[2*i]=i; modes[2*i+1]=s->mode[i]; }
    send(c,0x33,modes,sizeof modes);
    for(uint8_t i=0;i<4;++i) send2(c,6,0x23+i,s->window[i]);
    event(c,0,0,c->muted ? 2 : 3);
    event(c,0,0,c->acc ? 0x31 : 0x32);
    send_reverse(c);
}
static void ask_reboot(Core *c) {
    if(!c->reboot) { c->reboot=true; c->reboot_at=c->now; }
}
static void alive(Core *c) { c->alive=true; c->cycles=0; }
static void unmute(Core *c) { c->muted=c->resuming=false; c->mute_at=c->now-T_UNMUTE; }
static void power_command(Core *c, uint8_t code) {
    switch(code) {
    case 0x56: case 0x60: alive(c); event(c,0,0x89,code); if(!c->user_muted) unmute(c); break;
    case 0x5D: case 0x70: ask_reboot(c); break;
    case 0x5F:
        if(c->power==PWR_ASK) {
            event(c,0xFC,0xCF,1); event(c,0,0x89,0x54);
            c->power=PWR_CONFIRM; c->since=c->learn_at=c->now;
        }
        break;
    case 0x61: if(c->power==PWR_CONFIRM) c->power=PWR_SETTLE; break;
    case 0x62: if(c->power==PWR_SETTLE) { c->power=PWR_SUSPEND; c->since=c->now; } break;
    case 0x71: {
        uint32_t t_temp=c->set.policy.temp_mute_ds ? (uint32_t)c->set.policy.temp_mute_ds*100u : T_TEMP_MUTE;
        c->temp_mute_until=(c->now+t_temp)|1u;
        if(c->out.spare!=PIN_RELEASED) { c->spare_until=0; c->spare_rise_until=(c->now+1510u)|1u; }
        break;
    }
    case 0x80: event(c,0,0x89,0x81); break;
    default: break;
    }
}
static void state_command(Core *c, uint8_t code) {
    switch(code) {
    case 0x00: announce(c); break;
    case 0x01: c->muted=true; c->resuming=false; if(!c->soft && !c->soft_at) c->soft_at=c->now|1; break;
    case 0x02: event(c,0,0x21,7); break;
    case 0x03: event(c,0,0x21,8); break;
    case 0x04: event(c,0,0x21,9); break;
    case 0x05:
        if(c->muted) { c->muted=false; c->user_muted=false; c->resuming=false; c->mute_at=c->now; c->spare_until=0; event(c,0,0,3); }
        else {
            c->muted=true; c->user_muted=true; c->resuming=false; event(c,0,0,2);
            if(c->out.spare!=PIN_RELEASED) { c->spare_rise_until=0; c->spare_until=(c->now+1410u)|1u; }
        }
        break;
    case 0x06: c->user_muted=false; if(c->muted) { c->muted=false; c->mute_at=c->now; } event(c,0,0,3); break;
    case 0x10: event(c,1,0x10,0); event(c,0,4,0); break;
    case 0x11: event(c,0,4,2); break;
    case 0x12: event(c,0,4,1); event(c,0xA1,2,0x5A); break;
    case 0x14: event(c,0,4,4); break;
    case 0x15: event(c,0,4,5); break;
    case 0x17: event(c,0,4,7); break;
    case 0x18: event(c,0,4,8); break;
    case 0x19: case 0x1F: event(c,0,4,9); break;
    case 0x1A: event(c,0,0xFD,0x82); event(c,0,4,0x15); break;
    case 0x1B: event(c,0,4,0x0E); break;
    case 0x1C: event(c,0,0,0x10); break;
    case 0x1E: event(c,0,4,7); event(c,0,0,0x11); break;
    case 0x23: event(c,0,4,0x20); break;
    case 0x24: event(c,0,4,0x21); break;
    case 0x25: event(c,0,4,0x22); break;
    case 0x26: event(c,0,4,0x23); break;
    case 0x28: event(c,0,4,0x41); break;
    case 0x29: event(c,0,4,0x42); break;
    case 0x2A: event(c,0,4,0x43); break;
    case 0x2B: event(c,0,4,0x44); break;
    case 0x2C: event(c,0,4,0x45); break;
    case 0x32: event(c,0,0x22,1); break;
    case 0x35: if(c->out.spare!=PIN_RELEASED) c->out.spare=PIN_LOW; c->spare_until=0; break;
    case 0x42: event(c,0,0x24,0); break;
    case 0x43: event(c,0,0x24,1); break;
    case 0x52: beep(c); break;
    case 0x53: c->beep_off=true; event(c,0,0x30,0); break;
    case 0x54: c->beep_off=false; event(c,0,0x30,1); break;
    case 0x56: c->amp_on=false; c->amp_explicit_off=true; event(c,0,0x56,0); break;
    case 0x57: c->amp_on=true; c->amp_explicit_off=false; event(c,0,0x56,1); break;
    case 0x62: c->ant_on=false; event(c,0,0x62,0); break;
    case 0x63: c->ant_on=true; event(c,0,0x62,1); break;
    case 0x96: c->panel_host=false; event(c,0,0x96,0); event(c,0,0x12,0); break;
    case 0x97: c->panel_host=true; event(c,0,0x96,1); event(c,0,0x13,0); break;
    case 0xA0: event(c,0,0,5); break;
    case 0xA1: event(c,0,0,4); break;
    case 0xA2: event(c,0,0,4); if(c->out.spare!=PIN_RELEASED) c->out.spare=PIN_HIGH; c->spare_until=0; break;
    case 0xA3: c->acc_pulse=10; break;
    case 0xC4: c->cam_host=false; event(c,0,0x23,2); break;
    case 0xC5: c->cam_host=true; event(c,0,0x23,3); event(c,0,0x12,0); break;
    case 0xC6: c->panel_host=false; event(c,0,0x12,0); break;
    case 0xC7: c->panel_host=true; event(c,0,0x13,0); break;
    case 0xDB: put(c,&c->set.bits[1],(uint8_t)(c->set.bits[1]&~0x80u)); send2(c,0x0C,15,0); break;
    case 0xDC: put(c,&c->set.bits[1],(uint8_t)(c->set.bits[1]|0x80u)); send2(c,0x0C,15,1); break;
    case 0xDE: event(c,0,4,6); break;
    case 0xF5: event(c,0,0xF5,0); break;
    case 0xF6: event(c,0,0xF5,1); break;
    default: break;
    }
}
static void steering_command(Core *c, uint8_t code) {
    if(code==1) { c->learning=true; c->learn_at=c->now; event(c,0x10,0x80,1); }
    else if(code==0) { c->learning=false; event(c,0x10,0x80,0); }
    else if(code==2) {
        c->learning=false;
        for(unsigned k=0;k<KEYS;++k) for(unsigned i=0;i<CHANNELS;++i) put(c,&c->set.steering[k][i],NONE);
        event(c,0x10,0x10,0); event(c,0x10,0x50,0); key_list(c);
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
static void count(uint16_t *counter) { if(*counter<UINT16_MAX) ++*counter; }
static void bus_send(Core *c, const uint8_t *data, unsigned n) {
    if(BUS_SIZE-(uint16_t)(c->bus_head-c->bus_tail)<n) { ++c->dropped; count(&c->bus_tx_dropped); return; }
    c->bus_tx_bytes+=n;
    while(n--) c->bus_tx[c->bus_head++&(BUS_SIZE-1)]=*data++;
}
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
static void update_thermal_fan(Core *c) {
    const Policy *pol=&c->set.policy;
    if(!pol->fan_on_c || c->power!=PWR_RUN) return;
    bool want=c->fan_auto;
    if(!c->temp_seen || age(c,c->temp_at)>=60000u) want=true;
    else if(c->soc_temp>=pol->fan_on_c) want=true;
    else if(c->soc_temp<=pol->fan_off_c) want=false;
    if(want!=c->fan_auto) {
        c->fan_auto=want;
        log_event(c,want ? EVT_FAN_ON : EVT_FAN_OFF,c->soc_temp);
    }
    c->out.fan=c->fan_auto ? PIN_HIGH : PIN_LOW;
}
static void policy_command(Core *c, const uint8_t *p, unsigned n) {
    if(n<1) return;
    Policy *pol=&c->set.policy;
    if(p[0]==0) {
        uint8_t out[1+sizeof(Policy)];
        out[0]=0;
        const uint8_t *src=(const uint8_t *)pol;
        for(unsigned i=0;i<sizeof(Policy);++i) out[1+i]=src[i];
        send(c,0xF1,out,sizeof out);
    } else if(p[0]==1 && n>=3 && p[1]<21u) {
        Settings trial=c->set;
        ((uint8_t *)&trial.policy)[p[1]]=p[2];
        if(!settings_valid(&trial)) return;
        uint8_t prev_fan=pol->fan_on_c;
        put(c,&((uint8_t *)pol)[p[1]],p[2]);
        if(p[1]==3 && c->acc) c->off_limit=default_off_limit(c);
        if(p[1]==4 && prev_fan && !pol->fan_on_c && c->power==PWR_RUN) c->out.fan=PIN_HIGH;
        send(c,0xF1,(uint8_t[]){1,p[1],p[2]},3);
    } else if(p[0]==2 && n>=2) {
        c->soc_temp=p[1]; c->temp_at=c->now; c->temp_seen=true;
        update_thermal_fan(c);
        send(c,0xF1,(uint8_t[]){2,c->soc_temp,(uint8_t)(c->out.fan==PIN_HIGH)},3);
    } else if(p[0]==3 && n>=5 && p[4]<=100) {
        for(unsigned i=0;i<3;++i) put(c,&pol->rgb[i],p[1+i]>254 && p[1+i]!=NONE ? 254 : p[1+i]);
        put(c,&pol->rgb_night_pct,p[4]);
        send(c,0xF1,(uint8_t[]){3,pol->rgb[0],pol->rgb[1],pol->rgb[2],pol->rgb_night_pct},5);
    }
}
static void send_diag(Core *c) {
    uint8_t dig_in=(uint8_t)((c->acc ? 1 : 0)|(c->reverse ? 2 : 0));
    uint8_t dig_out=(uint8_t)((c->out.supply==PIN_HIGH ? 1 : 0)|(c->out.host_power==PIN_HIGH ? 2 : 0)
        |(c->out.panel==PIN_HIGH ? 4 : 0)|(c->out.acc_out==PIN_HIGH ? 8 : 0)
        |(c->out.fan==PIN_HIGH ? 16 : 0)|(c->out.unmute==PIN_HIGH ? 32 : 0)
        |(c->out.amp==PIN_HIGH ? 64 : 0)|(c->out.ant==PIN_HIGH ? 128 : 0));
    uint16_t baud100=(uint16_t)(baud_of(c->set.baud)/100u);
    const Health *h=&c->health;
#define LOW(v) (uint8_t)((v)>255u ? 255u : (v))
#define TWO(v) (uint8_t)((v)>>8), (uint8_t)(v)
#define FOUR(v) (uint8_t)((v)>>24), (uint8_t)((v)>>16), TWO(v)
    const uint8_t d[]={1, c->in.supply, c->in.light, c->in.panel[0], c->in.panel[1], c->in.knob,
        c->in.steering[0], c->in.steering[1], c->in.steering[2], c->in.steering[3], c->in.steering[4], c->in.steering[5],
        dig_in, dig_out, c->out.backlight, c->soc_temp,
        TWO(h->bus_errors), TWO(c->bus_rx_bytes), TWO(c->bus_tx_bytes),
        LOW(h->bus_ore), LOW(h->bus_fe), LOW(h->bus_ne), LOW(h->bus_ovf), TWO(baud100),
        /* Appended later. Readers of the first 29 bytes are not affected. */
        TWO(h->bus_ore), TWO(h->bus_fe), TWO(h->bus_ne), TWO(h->bus_ovf),
        FOUR(c->bus_rx_bytes), FOUR(c->bus_tx_bytes), FOUR(c->bus_sent),
        TWO(c->bus_rx_dropped), TWO(c->bus_tx_dropped), TWO(c->bus_bad), h->bus_tx_on,
        /* Audio state appended (bytes 56..57). */
        c->set.gain, c->mute_reason};
#undef LOW
#undef TWO
#undef FOUR
    send(c,0xF2,d,sizeof d);
}
static void send_blackbox(Core *c) {
    uint8_t buf[12+EVENTS_MAX*4];
    const Health *h=&c->health;
    buf[0]=1;
    buf[1]=(uint8_t)(h->fault_pc>>24); buf[2]=(uint8_t)(h->fault_pc>>16);
    buf[3]=(uint8_t)(h->fault_pc>>8);  buf[4]=(uint8_t)h->fault_pc;
    buf[5]=(uint8_t)(h->fault_lr>>24); buf[6]=(uint8_t)(h->fault_lr>>16);
    buf[7]=(uint8_t)(h->fault_lr>>8);  buf[8]=(uint8_t)h->fault_lr;
    buf[9]=(uint8_t)(h->bus_errors>>8); buf[10]=(uint8_t)h->bus_errors;
    buf[11]=c->event_count;
    unsigned start=(c->event_head+EVENTS_MAX-c->event_count)%EVENTS_MAX;
    for(unsigned i=0;i<c->event_count;++i) {
        const EventLog *e=&c->events[(start+i)%EVENTS_MAX];
        buf[12+4*i]=(uint8_t)(e->up_s>>8); buf[13+4*i]=(uint8_t)e->up_s;
        buf[14+4*i]=e->code; buf[15+4*i]=e->arg;
    }
    send(c,0xF3,buf,12u+(unsigned)c->event_count*4u);
}
static void maint_command(Core *c, const uint8_t *p, unsigned n) {
    if(n<1) return;
    if(p[0]==1) {
        uint8_t prev_fan=c->set.policy.fan_on_c;
        policy_default(&c->set.policy);
        if(c->acc) c->off_limit=default_off_limit(c);
        if(prev_fan && c->power==PWR_RUN) c->out.fan=PIN_HIGH;
        changed(c);
        send(c,0xF4,(uint8_t[]){1,0},2);
    } else if(p[0]==2) {
        uint8_t buf[5+64]={2, 0, 0, 3, 0xFF};
        unsigned len=0;
        while(len<64 && build_version[len]) { buf[5+len]=(uint8_t)build_version[len]; ++len; }
        send(c,0xF4,buf,5+len);
    } else if(p[0]==3) {
        Health *h=&c->health;
        h->bus_errors=h->bus_ore=h->bus_fe=h->bus_ne=h->bus_ovf=0;
        c->bus_rx_bytes=c->bus_tx_bytes=c->bus_sent=0;
        c->bus_rx_dropped=c->bus_tx_dropped=c->bus_bad=0;
        c->bus_base[0]=c->bus_base[1]=c->bus_base[2]=0;
        c->bus_fe_logged=false; c->bus_clear=true;
        send(c,0xF4,(uint8_t[]){3,0},2);
    }
}
/* What a frame tells about the host. Our own tools' requests tell nothing. */
static uint8_t heard_in(uint8_t op, const uint8_t *p, unsigned n) {
    if((op>=0xF0 && op<=0xF4) || op==0xEB) return 0;
    if(op!=0x01) switch(op) {
    case 0x06: case 0x0A: case 0x0B: case 0x0C: case 0x32: case 0x61: case 0x67: case 0x7E: case 0x7F: case 0xB6:
        return HEARD_SETTING;
    default: return HEARD_OTHER;
    }
    if(n>=2 && p[0]==0xAA && (p[1]==0x56 || p[1]==0x60)) return HEARD_UP;
    return n>=2 && !p[0] && !p[1] ? HEARD_INIT : HEARD_STATE;
}
void core_prompt(Core *c) { event(c,0,0,0x21); }
/* p holds n argument bytes. Each case checks the arguments that it reads. */
static void command(Core *c, uint8_t op, const uint8_t *p, unsigned n) {
    Settings *s=&c->set;
    c->heard|=heard_in(op,p,n);
    switch(op) {
    case 0x01:
        if(n<2) break;
        if(p[0]==0xAA) power_command(c,p[1]);
        else if(p[0]==0) state_command(c,p[1]);
        else if(p[0]==9) c->out.infrared=infrared_word(p[1]);
        else if(p[0]==0x10) steering_command(c,p[1]);
        else if(p[0]==0x7A) { put(c,&s->can_opt,p[1]); event(c,0,0x7A,s->can_opt); }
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
            c->rtc_set=true;
        }
        break;
    case 0x30:
        if(c->out.spare!=PIN_RELEASED) c->out.spare=PIN_LOW;
        c->spare_until=0; break;
    case 0x32:
        for(;n>=2;n-=2,p+=2) if(p[0]<KEYS && p[1]<=6) { put(c,&s->mode[p[0]],p[1]); send2(c,0x33,p[0],p[1]); }
        break;
    case 0x35: if(n>=1) steering_store(c,p[0]); break;
    case 0x61:
        /* As the original: repeating the present protocol keeps the 7A option and gets no answer. */
        if(n<2 || (p[0]==s->protocol[0] && p[1]==s->protocol[1])) break;
        put(c,&s->protocol[0],p[0]); put(c,&s->protocol[1],p[1]);
        put(c,&s->can_opt,0);
        send(c,0x61,p,2); event(c,0,0x7A,0); break;
    case 0x67:
        if(n<3 || !baud_ok(baud_of(p))) break;
        /* What is queued already leaves at the old speed, and what follows waits for the new one. */
        if(!c->baud_hold && baud_of(p)!=c->out.baud) { c->baud_hold=true; c->baud_mark=c->bus_head; }
        for(unsigned i=0;i<3;++i) put(c,&s->baud[i],p[i]);
        send(c,0x67,p,3); break;
    case 0x76:
        if(n>=1 && c->out.spare!=PIN_RELEASED) {
            if(!p[0]) { c->out.spare=PIN_LOW; c->spare_until=0; }
            else {
                uint32_t ms=p[0]==1 ? 10u : (uint32_t)(p[0]-1u)*100u+10u;
                c->out.spare=PIN_HIGH; c->spare_until=(c->now+ms)|1u;
            }
        }
        break;
    case 0x7C: if(n>=1) c->out.fan=p[0] ? PIN_HIGH : PIN_LOW; break;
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
        if(n<sizeof s->panel) break;
        for(unsigned i=0;i<sizeof s->panel;++i) put(c,(uint8_t *)s->panel+i,p[i]);
        panel_list(c); break;
    case 0xE7: if(n>=2 && !p[1] && p[0]) event(c,0,0,5); break;
    case 0xE9: bus_send(c,p,n); break;
    case 0xEB: if(n>=2 && !p[0] && p[1]==1) { log_event(c,EVT_BOOTLOADER,0); c->out.bootloader=true; } break;
    case 0xF0: send_health(c); break;            /* Extensions, not stock requests. */
    case 0xF1: policy_command(c,p,n); break;
    case 0xF2: send_diag(c); break;
    case 0xF3: send_blackbox(c); break;
    case 0xF4: maint_command(c,p,n); break;
    default: break;                              /* Listed in the specification. */
    }
}
/* Tries every start position, so a damaged header cannot hide a following frame. */
static void parse(Core *c) {
    while(c->rx_length) {
        unsigned skip=1, have=c->rx_length;
        const uint8_t *r=c->rx;
        if(r[0]==0x88 && (have<2 || r[1]==0x55)) {
            if(have<4) return;
            unsigned length=(unsigned)r[2]<<8|r[3];
            if(length && length<=FRAME_MAX) {
                if(have<length+5) return;
                uint8_t check=0;
                for(unsigned i=2;i<length+4;++i) check^=r[i];
                if(check==r[length+4]) {
                    if(c->power>=PWR_RUN && c->power<PWR_SLEEP) alive(c);
                    command(c,r[4],r+5,length-1);
                    skip=length+5;
                } else ++c->bad_frames;
            } else ++c->bad_frames;
        }
        for(unsigned i=skip;i<have;++i) c->rx[i-skip]=c->rx[i];
        c->rx_length=(uint16_t)(have-skip);
    }
}
void core_byte(Core *c, uint8_t value) {
    if(c->rx_length==sizeof c->rx) c->rx_length=0;
    c->rx[c->rx_length++]=value; c->rx_at=c->now;
    parse(c);
}

/* -- Vehicle adapter --------------------------------------------------
 * Bytes go to the host unchanged and in order. Frames are only recognised to choose where a
 * block ends, so a wrong guess costs time or bandwidth but no data. POLICY_BUS_CHECK is the
 * exception: it drops damaged frames. */
void core_bus_reset(Core *c) { c->bus_length=c->bus_frame=0; c->bus_resync=false; }
static bool checks_bus(const Core *c) { return c->set.policy.flags&POLICY_BUS_CHECK; }
/* Length of the frame that starts here, have+1 while its length is still to come, or 0. */
static unsigned bus_expected(const uint8_t *p, unsigned have) {
    unsigned want=0;
    if(p[0]==0xFF || p[0]==0xF0 || p[0]==0xF3) return 1;
    if(p[0]==0x2E) {                            /* 2E type n data check. */
        if(have<3) return have+1;
        want=p[2]+4u;
    } else if(p[0]==0xAA || p[0]==0x5A) {       /* AA 55 or 5A A5, n type data check. */
        if(have<2) return have+1;
        if(p[1]!=(p[0]^0xFF)) return 0;
        if(have<3) return have+1;
        want=p[2]+5u;
    } else if(p[0]>=0xFC) {                     /* FC, FD or FE, n data check. */
        if(have<2) return have+1;
        if(p[1]>=3) want=p[1]+1u;
    }
    return want<=sizeof ((Core *)0)->bus_rx ? want : 0;
}
/* Only for the formats that have one checksum rule in the host's parsers. */
static bool bus_intact(const uint8_t *p, unsigned want) {
    unsigned from=p[0]==0x2E ? 1 : p[0]==0xAA || p[0]==0x5A ? 2 : 0;
    if(!from) return true;
    uint8_t sum=0;
    for(unsigned i=from;i<want-1;++i) sum=(uint8_t)(sum+p[i]);
    return p[want-1]==(uint8_t)(from==1 ? ~sum : sum-1);
}
static unsigned host_queue(const Core *c) { return (uint16_t)(c->tx_head-c->tx_tail); }
static void bus_remove(Core *c, unsigned at, unsigned n) {
    c->bus_length=(uint8_t)(c->bus_length-n);
    for(unsigned i=at;i<c->bus_length;++i) c->bus_rx[i]=c->bus_rx[i+n];
}
/* The rest of the transmit buffer is kept for keys and power messages. */
static void bus_emit(Core *c, unsigned n) {
    if(host_queue(c)+n+6>BUS_TX_LIMIT) { ++c->dropped; count(&c->bus_rx_dropped); }
    else send(c,0xE9,c->bus_rx,n);
    bus_remove(c,0,n);
    c->bus_frame=(uint8_t)(c->bus_frame>n ? c->bus_frame-n : 0);
}
/* While the host link is behind, frames share a block, which saves six bytes for each. */
static void bus_release(Core *c) {
    if(c->bus_frame && host_queue(c)<BUS_BACKLOG) bus_emit(c,c->bus_frame);
    if(c->bus_length==sizeof c->bus_rx) bus_emit(c,c->bus_frame ? c->bus_frame : c->bus_length);
}
/* Drops the first byte of a damaged frame, then up to where another one could start. That goes on
 * until an intact frame or a pause, because the rest can contain a start byte by chance. */
static void bus_damaged(Core *c) {
    if(!c->bus_resync) count(&c->bus_bad);
    c->bus_resync=true;
    unsigned n=1;
    while(c->bus_frame+n<c->bus_length) {
        uint8_t v=c->bus_rx[c->bus_frame+n];
        if(v==0x2E || v==0xAA || v==0x5A) break;
        ++n;
    }
    bus_remove(c,c->bus_frame,n);
}
static void bus_scan(Core *c) {
    while(c->bus_length>c->bus_frame) {
        const uint8_t *p=c->bus_rx+c->bus_frame;
        unsigned have=c->bus_length-c->bus_frame, want=bus_expected(p,have);
        if(checks_bus(c) && ((want && have>=want && !bus_intact(p,want)) || (!want && (p[0]==0x2E || c->bus_resync)))) { bus_damaged(c); continue; }
        if(want ? have<want : have<BUS_BATCH) break;
        c->bus_resync=false;
        c->bus_frame=(uint8_t)(c->bus_frame+(want ? want : have));
    }
    bus_release(c);
}
void core_bus(Core *c, uint8_t value) {
    ++c->bus_rx_bytes;
    c->bus_last=c->now;
    if(c->bus_length==c->bus_frame) {
        if(c->bus_resync && value!=0x2E && value!=0xAA && value!=0x5A) return;
        c->bus_at=c->now;
    }
    c->bus_rx[c->bus_length++]=value;
    bus_scan(c);
}
/* A known frame may take as long as it needs, provided its bytes keep coming. */
static void bus_timeout(Core *c) {
    while(c->bus_length>c->bus_frame) {
        const uint8_t *p=c->bus_rx+c->bus_frame;
        unsigned want=bus_expected(p,c->bus_length-c->bus_frame);
        if(age(c,want ? c->bus_last : c->bus_at)<T_BUS_FLUSH) break;
        if(checks_bus(c) && (p[0]==0x2E || c->bus_resync)) { bus_damaged(c); bus_scan(c); continue; }
        c->bus_frame=c->bus_length;
    }
    if(age(c,c->bus_last)>=T_BUS_FLUSH) c->bus_resync=false;
    bus_release(c);
}
/* Once for each drive, so that a noisy line cannot push other events out of the log. */
static void bus_report(Core *c) {
    const uint16_t now[3]={c->health.bus_ovf,c->health.bus_ore,c->health.bus_fe};
    static const uint8_t limit[3]={1,16,16};
    for(unsigned i=0;i<3 && !c->bus_fe_logged;++i) {
        unsigned more=(uint16_t)(now[i]-c->bus_base[i]);
        if(more<limit[i]) continue;
        c->bus_fe_logged=true;
        log_event(c,EVT_BUS_ERR,(uint8_t)(more>255 ? 255 : more));
    }
}
static void bus_rearm(Core *c) {
    c->bus_base[0]=c->health.bus_ovf; c->bus_base[1]=c->health.bus_ore; c->bus_base[2]=c->health.bus_fe;
    c->bus_fe_logged=false;
}

/* -- Power ------------------------------------------------------------ */
static bool running(const Core *c) { return c->power>=PWR_RUN && c->power<=PWR_SETTLE; }
static void rest(Core *c) {
    c->alive=c->ready=c->soft=c->reboot=c->learning=c->panel_learning=false;
    c->panel_host=c->amp_on=c->amp_explicit_off=c->ant_on=c->cam_host=c->crank_mute_logged=false;
    c->soft_at=0; c->temp_mute_until=0; c->spare_until=0; c->spare_rise_until=0; c->amp_on_at=0; c->amp_off_until=0;
    c->muted=true; c->user_muted=false; c->resuming=false; c->mute_reason=0x41u; c->heartbeat=NONE;
    c->out.unmute=PIN_LOW; c->out.amp=PIN_LOW; c->out.ant=PIN_LOW;
}
static void cut(Core *c, uint16_t wait) {
    rest(c);
    c->out.power_key=PIN_HIGH; c->out.camera=c->out.supply=c->out.host_power=PIN_LOW;
    c->power=PWR_OFF; c->since=c->now; c->wait=wait;
}
/* A clear bit 6 in the option mask selects full power-off instead of suspend. */
static bool suspends(const Core *c) { return c->set.mask&0x40; }
static void release(Core *c) {
    rest(c); c->panel_on=c->panel_ending=false;
    log_event(c,EVT_SLEEP,0);
    c->power=PWR_SLEEP; c->since=c->now;
    c->out.camera=c->out.panel=c->out.acc_out=c->out.fan=PIN_RELEASED;
    c->out.gain0=c->out.gain1=c->out.amp=c->out.ant=PIN_RELEASED;
    if(c->out.spare!=PIN_RELEASED) c->out.spare=PIN_LOW;
    c->out.host_power=PIN_LOW; c->out.sleep=true;
}
static void run(Core *c) {
    c->panel_wait=c->power==PWR_HOST && c->started ? T_PANEL_AGAIN : T_PANEL;
    c->power=PWR_RUN; c->since=c->alive_since=c->off_since=c->panel_at=c->now; c->alive=false;
    c->out.power_key=PIN_RELEASED; c->second_at=c->now;
}
static void deep(Core *c) {
    c->out.supply=c->out.power_key=PIN_LOW; c->power=PWR_DEEP;
}
static void awake(Core *c) {
    c->cycles=0; c->out.sleep=false; c->out.camera=PIN_HIGH; c->out.fan=PIN_HIGH; c->out.panel=c->out.acc_out=PIN_LOW;
    c->out.amp=c->out.ant=PIN_LOW;
    c->temp_seen=false; c->fan_auto=true;
    log_event(c,EVT_WAKE,0);
    bus_rearm(c);
    if(c->out.spare!=PIN_RELEASED) c->out.spare=PIN_HIGH;
}
/* The host resumes on a low pulse on its power key. */
static void wake(Core *c, uint16_t lead) {
    c->started=true;
    c->out.power_key=PIN_HIGH; c->power=PWR_WAKE; c->since=c->now; c->wait=lead;
}
static void power(Core *c) {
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
            c->started=true; c->out.power_key=PIN_HIGH; event(c,0,0,0x61);
        }
        if(c->heartbeat!=NONE && age(c,c->heartbeat_at)>=c->heartbeat*1000u+T_BEAT) { c->heartbeat=NONE; ask_reboot(c); }
        uint32_t t_lead=(uint32_t)c->set.policy.mute_lead_ds*100u;
        if(c->reboot && age(c,c->reboot_at)>=(t_lead>T_SHUTDOWN ? t_lead : T_SHUTDOWN)) {
            event(c,0,0x12,0); event(c,0,0,0); cut(c,T_SUPPLY_CUT); break;
        }
        if(c->acc) {
            c->off_since=c->now;
            /* After an ignition return, sound waits for the host's next sign of life. */
            if(c->resuming && age(c,c->alive_since)>=T_ALIVE) unmute(c);
            if(!c->alive && !c->low && age(c,c->alive_since)>=T_ALIVE && c->cycles<CYCLE_LIMIT && !c->steady) {
                ++c->cycles; log_event(c,EVT_HOST_RESTART,c->cycles); cut(c,T_SUPPLY_CUT);
            }
        } else if(age(c,c->off_since)==T_OFF_NOTICE) event(c,0,0,0);
        else if(age(c,c->off_since)>=c->off_limit) {
            c->out.acc_out=PIN_LOW; event(c,0,0,0); event(c,0,0x89,0x53);
            c->power=PWR_ASK; c->since=c->learn_at=c->now; c->learning=false;
        }
        break;
    case PWR_ASK:
        if(c->acc) { event(c,0xFC,0xCF,1); event(c,0,0x89,0x54); wake(c,T_KEY_WARM); }
        else if(age(c,c->since)>=T_ASK_LIMIT) {
            /* A host that never answers must not keep the vehicle battery loaded. */
            event(c,0xFC,0xCF,0); release(c); deep(c);
        } else if(age(c,c->learn_at)>=1000) { c->learn_at=c->now; event(c,0,0x89,0x53); }
        break;
    case PWR_CONFIRM: case PWR_SETTLE:           /* Waiting for the host to agree, then to finish. */
        if(c->acc) wake(c,T_KEY_WARM);
        else if(age(c,c->since)>=T_CONFIRM_LIMIT) { release(c); deep(c); }
        else if(age(c,c->learn_at)>=T_REMIND) {
            c->learn_at=c->now; event(c,0,0x89,c->power==PWR_SETTLE ? 0x55 : 0x54);
        }
        break;
    case PWR_SUSPEND:                            /* The host is going down. Finish even if the ignition returns. */
        if(c->acc || age(c,c->since)>=(suspends(c) ? T_SUSPEND : T_SUSPEND_OFF)) release(c);
        break;
    case PWR_SLEEP:
        if(c->acc) { awake(c); wake(c,T_KEY_COLD); }
        else if(age(c,c->since)>=(suspends(c) ? T_DEEP : T_DEEP_OFF)) deep(c);
        break;
    case PWR_DEEP: if(c->acc) { awake(c); wake(c,100); } break;
    case PWR_WAKE:
        if(age(c,c->since)==c->wait && c->out.supply==PIN_HIGH) c->out.power_key=PIN_LOW;
        if(age(c,c->since)==c->wait+100u) c->out.host_power=c->out.supply=PIN_HIGH;
        if(age(c,c->since)>=c->wait+(uint32_t)T_KEY_LOW) { run(c); c->out.power_key=PIN_HIGH; }
        break;
    }
}
static bool is_night(const Core *c) {
    if(c->in.light<128) return true;
    if(!c->rtc_set) return false;
    unsigned now=(unsigned)c->rtc[3]*60u+c->rtc[4];
    unsigned start=(unsigned)c->set.window[0]*60u+c->set.window[1];
    unsigned end=(unsigned)c->set.window[2]*60u+c->set.window[3];
    if(start==end) return false;
    return start<end ? (now>=start && now<end) : (now>=start || now<end);
}
static void outputs(Core *c) {
    const Policy *pol=&c->set.policy;
    bool on=c->power==PWR_RUN && c->acc && !c->soft && !c->low && !c->reboot && !c->soft_at;
    uint32_t t_unmute=pol->unmute_lag_ds ? (uint32_t)pol->unmute_lag_ds*100u : T_UNMUTE;
    uint32_t t_lead=(uint32_t)pol->mute_lead_ds*100u;
    bool lead_mute=t_lead && !c->acc && c->power==PWR_RUN && age(c,c->off_since)+t_lead>=c->off_limit;
    uint8_t s_low=pol->low_off ? pol->low_off : SUPPLY_LOW;
    bool crank_mute=(pol->flags&POLICY_CRANK_MUTE) && c->in.supply<=s_low;
    if(c->power==PWR_RUN) {
        if(c->acc_pulse) { --c->acc_pulse; c->out.acc_out=PIN_LOW; }
        else if(c->acc && age(c,c->since)>=T_FIRST) c->out.acc_out=PIN_HIGH;
        c->out.camera=(c->reverse || c->cam_host) ? PIN_LOW : PIN_HIGH;
        bool temp_mute=c->temp_mute_until && (int32_t)(c->now-c->temp_mute_until)<0;
        if(!temp_mute) c->temp_mute_until=0;
        if(c->spare_until && (int32_t)(c->now-c->spare_until)>=0) {
            c->spare_until=0;
            if(c->out.spare!=PIN_RELEASED) c->out.spare=PIN_LOW;
        }
        if(c->spare_rise_until && (int32_t)(c->now-c->spare_rise_until)>=0) {
            c->spare_rise_until=0;
            if(c->out.spare!=PIN_RELEASED) c->out.spare=PIN_HIGH;
        }
        if(crank_mute && !c->crank_mute_logged) { c->crank_mute_logged=true; log_event(c,EVT_CRANK_MUTE,c->in.supply); }
        else if(!crank_mute) c->crank_mute_logged=false;
        bool want_amp=c->amp_on || ((pol->flags&POLICY_AMP_ALWAYS_ON) && !c->amp_explicit_off);
        if(c->reboot || (t_lead && !c->acc && age(c,c->off_since)>=t_lead)) want_amp=false;
        if(want_amp) {
            if(c->out.amp!=PIN_HIGH) { c->out.amp=PIN_HIGH; c->amp_on_at=c->now; }
            c->amp_off_until=0;
        } else if(c->out.amp==PIN_HIGH) {
            if(pol->amp_off_ds) {
                if(!c->amp_off_until) c->amp_off_until=(c->now+(uint32_t)pol->amp_off_ds*100u)|1u;
                else if((int32_t)(c->now-c->amp_off_until)>=0) { c->amp_off_until=0; c->out.amp=PIN_LOW; }
            } else {
                c->out.amp=PIN_LOW;
            }
        }
        bool rev_mute=(pol->flags&POLICY_REV_MUTE) && c->reverse;
        bool amp_warming=pol->amp_on_ds && c->out.amp==PIN_HIGH && age(c,c->amp_on_at)<(uint32_t)pol->amp_on_ds*100u;
        bool amp_stopping=c->amp_off_until!=0;
        bool lag_mute=age(c,c->mute_at)<t_unmute;
        c->mute_reason=(uint8_t)((c->muted ? 1 : 0)|(temp_mute ? 2 : 0)|(crank_mute ? 4 : 0)
            |(rev_mute ? 8 : 0)|(amp_warming ? 16 : 0)|((amp_stopping || lead_mute) ? 32 : 0)
            |((!on || !c->alive) ? 64 : 0)|(lag_mute ? 128 : 0));
        c->out.unmute=c->mute_reason==0 ? PIN_HIGH : PIN_LOW;
        c->out.ant=on && c->ant_on ? PIN_HIGH : PIN_LOW;
        update_thermal_fan(c);
        bool show=on && (c->ready ? c->panel_host : !c->reverse);
        /* The panel goes off a little after the ignition, even if the ignition returns meanwhile. */
        bool ending=c->panel_ending && !c->reverse && !c->soft && !c->low && !c->reboot && !c->soft_at;
        if(ending) show=age(c,c->panel_end)<T_PANEL_OFF;
        if(!show) c->panel_at=c->now;
        bool panel_on=show && (c->panel_on || (c->ready && c->panel_host) || age(c,c->panel_at)>=c->panel_wait);
        if(panel_on!=c->panel_on) {
            c->panel_on=panel_on;
            if(!c->ready) {
                if(panel_on) { event(c,0,0,1); event(c,0,0,0x21); event(c,1,0x21,1); event(c,0,5,0xF2); }
                else { if(!ending) event(c,0,0x12,0); c->panel_ending=false; }
                send_reverse(c);
            } else if(!panel_on) {
                c->panel_ending=false;
            }
        }
        c->out.panel=panel_on ? PIN_HIGH : PIN_LOW;
    }
    if(!c->out.sleep) {
        c->out.gain0=c->set.gain&1 ? PIN_HIGH : PIN_LOW;
        c->out.gain1=c->set.gain&2 ? PIN_HIGH : PIN_LOW;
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
        c->out.backlight=c->bl_shown && !g ? 1 : g;
    } else c->out.backlight=c->bl_shown;
    c->out.baud=baud_of(c->set.baud);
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
        for(unsigned i=0;i<3;++i) c->out.color[i]=(uint8_t)((uint32_t)c->set.policy.rgb[i]*dim/100u);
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
static void every_second(Core *c) {
    if(c->rtc_set && ++c->rtc[5]>=60) {
        c->rtc[5]=0;
        if(++c->rtc[4]>=60) { c->rtc[4]=0; if(++c->rtc[3]>=24) c->rtc[3]=0; }
    }
    uint8_t slot=c->seconds++%3;
    event(c,0,0x17,0);
    if(!c->ready) send(c,0x0A,(uint8_t[]){c->set.mask,0,0},3);
    if(c->acc) event(c,0,0,0x31);
    else { event(c,0,0,0x20); event(c,0,0,0x22); event(c,0,0,0x32); }
    if(!c->acc || c->low || c->soft) event(c,0,0x88,0);
    else if(c->ready ? !slot : c->panel_on) { event(c,0,0,1); if(!c->ready) event(c,0,0,0x21); }
    if(slot==0) event(c,0,6,1);
    if(slot==2) { event(c,0,5,0xF2); event(c,0,0xD1,c->in.supply); event(c,0,0xD2,c->in.light); }
}
static void input_changes(Core *c) {
    const Policy *pol=&c->set.policy;
    if((pol->flags&POLICY_HW_RECOVERY) && c->now<3000u) {
        if(c->in.panel[0]<0x40 && c->in.panel[1]<0x40) {
            if(!c->chord_since) c->chord_since=c->now;
            else if(age(c,c->chord_since)>=1500u) { log_event(c,EVT_BOOTLOADER,1); c->out.bootloader=true; }
        } else c->chord_since=0;
    }
    if(settle(&c->acc_filter,c->in.acc,c->in.acc ? T_ACC : T_ACC_LOST)) {
        c->acc=c->acc_filter.stable;
        c->alive_since=c->off_since=c->panel_at=c->now;
        c->cycles=0; c->panel_wait=T_PANEL_AGAIN;
        if(c->acc) { c->soft=false; c->soft_at=0; c->off_limit=default_off_limit(c); log_event(c,EVT_ACC_ON,0); }
        else {
            log_event(c,EVT_ACC_OFF,0);
            if(c->panel_on && !c->panel_ending) { c->panel_ending=true; c->panel_end=c->now; }
            c->ready=false; c->heartbeat=NONE; }
        if(running(c)) event(c,0,0,c->acc ? 0x31 : 0x32);
        if(c->acc && c->alive) c->muted=c->resuming=true;
    }
    if(settle(&c->reverse_filter,c->in.reverse,T_REVERSE)) {
        c->reverse=c->reverse_filter.stable;
        c->reverse_left=10; c->reverse_at=c->reverse_since=c->now;
        if(c->power==PWR_RUN) { send_reverse(c); event(c,0,0x12,0); }
    } else if(c->reverse_left && age(c,c->reverse_at)>=100) {
        --c->reverse_left; c->reverse_at=c->now;
        if(c->power==PWR_RUN) send_reverse(c);
    }
    if(c->reverse!=c->reverse_shown && age(c,c->reverse_since)>=T_REVERSE_SHOWN) {
        c->reverse_shown=c->reverse;
        if(c->power==PWR_RUN) event(c,0,4,c->reverse ? 6 : 14);
    }
    /* PA13 function unknown. Stock defers its first rise after ACC loss
     * even if the host had already blanked the panel. */
    if(c->now>=T_SPARE && c->out.spare==PIN_RELEASED && c->power==PWR_RUN &&
       (c->acc || age(c,c->off_since)>=T_PANEL_OFF)) c->out.spare=PIN_HIGH;
    if(c->out.spare==PIN_HIGH && c->reverse && age(c,c->reverse_since)>=T_SPARE_REVERSE) c->out.spare=PIN_LOW;
    uint8_t s_low=pol->low_off ? pol->low_off : SUPPLY_LOW;
    uint8_t s_ok=pol->low_on ? pol->low_on : SUPPLY_OK;
    uint32_t t_low=pol->crank_ds ? (uint32_t)pol->crank_ds*100u : T_LOW;
    if(c->in.supply>s_low) c->low_since=c->now;
    /* Asleep nothing is sampled, and a repeated reading cannot end a low supply. */
    if(c->in.supply<s_ok || c->out.sleep) c->ok_since=c->now;
    if(!c->low && age(c,c->low_since)>=t_low) { c->low=true; c->ready=false; log_event(c,EVT_LOW_VOLT,c->in.supply); }
    if(c->low && age(c,c->low_since)==t_low+T_OFF_NOTICE && running(c)) event(c,0,0,0);
    if(c->low && age(c,c->ok_since)>=T_OK) {
        c->low=false; c->alive_since=c->mute_at=c->now; c->panel_at=c->now-c->panel_wait;
    }
    if(c->soft_at && age(c,c->soft_at)>=T_SHUTDOWN) {
        c->soft=true; c->soft_at=0; c->ready=false;
        event(c,0,0x12,0); event(c,0,0x88,0); event(c,0,0,0);
    }
}
void core_init(Core *c, const Settings *settings, const char *version) {
    *c=(Core){0};
    if(settings && settings_valid(settings)) c->set=*settings; else settings_default(&c->set);
    build_version=version;
    c->off_limit=default_off_limit(c); c->heartbeat=NONE;
    c->panel_pending=c->panel_down=c->press.key=c->last_key=NONE;
    c->bl_shown=c->set.backlight;
    c->steer_filter=(Debounce){NONE,NONE,0};
    for(unsigned r=0;r<PANEL_ROWS;++r) c->panel_filter[r]=(Debounce){IDLE,IDLE,0};
    c->out.fan=PIN_HIGH; c->out.spare=PIN_RELEASED; c->fan_auto=true;
    c->out.panel=c->out.acc_out=PIN_LOW;
    log_event(c,EVT_BOOT,0);
    cut(c,T_SUPPLY_COLD);
}
void core_tick(Core *c, const Inputs *in) {
    ++c->now; c->in=*in;
    if(c->rx_length && age(c,c->rx_at)>=T_FRAME) {
        /* Give up on an unfinished frame, but keep whatever follows its first byte. */
        ++c->bad_frames; --c->rx_length;
        for(unsigned i=0;i<c->rx_length;++i) c->rx[i]=c->rx[i+1];
        c->rx_at=c->now; parse(c);
    }
    input_changes(c);
    power(c);
    outputs(c);
    color(c);
    if(c->power==PWR_RUN) {
        steering(c); panel_keys(c); knob(c);
        if(age(c,c->second_at)>=1000) { c->second_at+=1000; every_second(c); }
    } else { c->press=(Press){.key=NONE}; c->panel_down=NONE; }
    bus_timeout(c);
    bus_report(c);
    if(c->out.beep && (int32_t)(c->now-c->beep_until)>=0) c->out.beep=false;
    /* Save once edits stop, and before power can be removed. */
    c->out.save=false;
    /* Never write flash while the supply is failing. */
    if(c->dirty && !c->low && (age(c,c->dirty_at)>=T_SAVE || c->power>PWR_RUN || c->power<PWR_RUN)) {
        c->dirty=false; c->out.save=true;
    }
}
