#include "scenario.h"
#include "core.h"
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

enum { LINE=200, SENT=16384, WORDS=48, LIMIT=86400000 };
static const char *const phases[]={"off","supply","host","run","ask","confirm","settle","suspend","sleep","deep","wake"};
static const char *const ipm_names[]={"off","starting","running","cranking","retained_accessory","suspend_pending",
    "fast_sleep","deep_sleep","low_battery_shutdown","wake","fault_recovery"};
static const char *const names[]={"supply","host","key","a8","sound","panel","acc","fan","sleep","mute","amp","antenna","beep","avdd0","avdd1"};

typedef struct {
    Core core;
    Inputs in;
    bool host, trace_audio;
    uint8_t last_audio[7];
    uint32_t alive_at;
    uint8_t sent[SENT], bus_sent_buf[512];
    unsigned length, answered, bus_sent_len;
    ScenarioPrint print;
    void *context;
} Run;

static void say(Run *r, const char *text) {
    char line[LINE*2+32];
    (void)snprintf(line,sizeof line,"%lu %s",(unsigned long)r->core.now,text);
    r->print(r->context,line);
}
static unsigned pack(uint8_t *to, const uint8_t *p, unsigned n) {
    uint8_t check=(uint8_t)(n>>8^n);
    to[0]=0x88; to[1]=0x55; to[2]=(uint8_t)(n>>8); to[3]=(uint8_t)n;
    for(unsigned i=0;i<n;++i) { to[4+i]=p[i]; check^=p[i]; }
    to[4+n]=check;
    return n+5;
}
static void deliver(Run *r, const uint8_t *p, unsigned n) {
    uint8_t frame[FRAME_MAX+5];
    unsigned size=pack(frame,p,n);
    for(unsigned i=0;i<size;++i) core_byte(&r->core,frame[i]);
}
static unsigned seen(const Run *r, const uint8_t *p, unsigned n) {
    uint8_t frame[WORDS+5];
    unsigned size=pack(frame,p,n), count=0;
    for(unsigned i=0;i+size<=r->length;++i) if(!memcmp(r->sent+i,frame,size)) ++count;
    return count;
}
/* A booted host: reports itself every two seconds and agrees to suspend. */
static void answer(Run *r) {
    if(r->core.out.host_power!=PIN_HIGH) { r->alive_at=r->core.now; r->answered=r->length; return; }
    if(r->core.now-r->alive_at>=2000) { r->alive_at=r->core.now; deliver(r,(const uint8_t[]){1,0xAA,0x60},3); }
    for(;r->answered+9<=r->length;++r->answered) {
        static const uint8_t ask[]={0x88,0x55,0,4,1,0,0x89}, reply[]={0x5F,0x61,0x62};
        const uint8_t *at=r->sent+r->answered;
        if(!memcmp(at,ask,sizeof ask) && at[7]>=0x53 && at[7]<=0x55)
            deliver(r,(const uint8_t[]){1,0xAA,reply[at[7]-0x53]},3);
    }
}
/* Record the delivered levels, including the second mute and changes of cause
 * while PB6 is already low. The generated expectations can be replayed as-is. */
static void audio_edges(Run *r, bool initial) {
    const Outputs *o=&r->core.out;
    uint8_t state[]={(uint8_t)o->unmute,(uint8_t)o->mute,(uint8_t)o->amp,(uint8_t)o->avdd0,(uint8_t)o->avdd1,(uint8_t)o->beep,r->core.mute_reason};
    static const char *const pins[]={"sound","mute","amp","avdd0","avdd1","beep"};
    static const char *const levels[]={"off","on","released"};
    char text[48];
    for(unsigned i=0;i<sizeof state;++i) {
        if(!initial && state[i]==r->last_audio[i]) continue;
        if(i<sizeof pins/sizeof *pins)
            (void)snprintf(text,sizeof text,"expect %s %s",pins[i],levels[state[i]]);
        else (void)snprintf(text,sizeof text,"expect mute_mask %u",(unsigned)state[i]);
        say(r,text);
    }
    memcpy(r->last_audio,state,sizeof state);
}
static void tick(Run *r) {
    Power before=r->core.power;
    if(r->host) answer(r);
    core_tick(&r->core,&r->in);
    r->in.supply_sampled=false;
    if(r->trace_audio) audio_edges(r,false);
    r->core.out.save=false; r->core.out.infrared=0;
    for(int v;(v=core_host_tx(&r->core))>=0;) {
        /* Only recent traffic is needed. Keep the newer half. */
        if(r->length==SENT) {
            memmove(r->sent,r->sent+SENT/2,SENT/2); r->length=SENT/2;
            r->answered=r->answered>SENT/2 ? r->answered-SENT/2 : 0;
        }
        r->sent[r->length++]=(uint8_t)v;
    }
    for(int v;(v=core_bus_tx(&r->core))>=0;) {
        if(r->bus_sent_len<sizeof r->bus_sent_buf) r->bus_sent_buf[r->bus_sent_len++]=(uint8_t)v;
    }
    if(r->core.baud_hold && core_baud_due(&r->core)) core_baud_applied(&r->core);
    if(before!=r->core.power) {
        char text[64];
        (void)snprintf(text,sizeof text,"power %s -> %s",phases[before],phases[r->core.power]);
        say(r,text);
    }
}
static unsigned line_of(const Run *r, const char *name) {
    const Outputs *o=&r->core.out;
    const unsigned level[]={o->supply,o->host_power,o->power_key,o->camera,o->unmute,o->panel,o->acc_out,o->fan,o->sleep,o->mute,o->amp,o->antenna,o->beep,o->avdd0,o->avdd1};
    for(unsigned i=0;i<sizeof names/sizeof *names;++i) if(!strcmp(name,names[i])) return level[i];
    return UINT_MAX;
}
static bool value(const char *text, int base, unsigned long max, unsigned long *to) {
    char *end;
    if(!text || !*text || strspn(text,"0123456789abcdefABCDEF")!=strlen(text)) return false;
    *to=strtoul(text,&end,base);
    return !*end && *to<=max;
}
static bool flag(const char *text, bool *to) {
    if(!text || (strcmp(text,"on") && strcmp(text,"off"))) return false;
    *to=!strcmp(text,"on");
    return true;
}
/* Null when done, otherwise the reason. word[1] is the command. */
static const char *execute(Run *r, char **word, unsigned count, bool *held) {
    const char *what=word[1];
    unsigned long n, k;
    uint8_t payload[WORDS];
    if(!strcmp(what,"send") || (!strcmp(what,"expect") && count>2 && (!strcmp(word[2],"sent") || !strcmp(word[2],"silent")))) {
        unsigned from=what[0]=='s' ? 2 : 3, size=0;
        for(unsigned i=from;i<count;++i) { if(!value(word[i],16,255,&n)) return "bad byte"; payload[size++]=(uint8_t)n; }
        if(!size) return "no payload";
        if(what[0]=='s') deliver(r,payload,size);
        else *held=(seen(r,payload,size)>0)==!strcmp(word[2],"sent");
        return 0;
    }
    if(count==4 && !strcmp(what,"trace") && !strcmp(word[2],"audio")) {
        if(!flag(word[3],&r->trace_audio)) return "on or off";
        if(r->trace_audio) audio_edges(r,true);
        return 0;
    }
    if(count==4 && !strcmp(what,"expect") && !strcmp(word[2],"mute_mask")) {
        if(!value(word[3],10,255,&n)) return "0 to 255";
        *held=r->core.mute_reason==n; return 0;
    }
    if(!strcmp(what,"acc") && count==3) return flag(word[2],&r->in.acc) ? 0 : "on or off";
    if(!strcmp(what,"reverse") && count==3) return flag(word[2],&r->in.reverse) ? 0 : "on or off";
    if(!strcmp(what,"host") && count==3) { r->alive_at=r->core.now; r->answered=r->length; return flag(word[2],&r->host) ? 0 : "on or off"; }
    if(!strcmp(what,"can") && count>=3) {
        for(unsigned i=2;i<count;++i) {
            if(!value(word[i],16,255,&n)) return "bad CAN byte";
            core_bus(&r->core,(uint8_t)n);
        }
        return 0;
    }
    if(!strcmp(what,"can_err") && count==4) {
        if(!value(word[3],10,65535,&n)) return "0 to 65535";
        if(!strcmp(word[2],"ore")) r->core.health.bus_ore=(uint16_t)n;
        else if(!strcmp(word[2],"fe")) r->core.health.bus_fe=(uint16_t)n;
        else if(!strcmp(word[2],"ne")) r->core.health.bus_ne=(uint16_t)n;
        else if(!strcmp(word[2],"ovf")) r->core.health.bus_ovf=(uint16_t)n;
        else return "ore, fe, ne or ovf";
        return 0;
    }
    if(!strcmp(what,"expect") && count>=4 && !strcmp(word[2],"can_tx")) {
        unsigned size=0;
        for(unsigned i=3;i<count;++i) { if(!value(word[i],16,255,&n)) return "bad byte"; payload[size++]=(uint8_t)n; }
        *held=false;
        for(unsigned i=0;i+size<=r->bus_sent_len;++i) if(!memcmp(r->bus_sent_buf+i,payload,size)) { *held=true; break; }
        return 0;
    }
    if(!strcmp(what,"expect") && count==4 && !strcmp(word[2],"baud")) {
        if(!value(word[3],10,500000,&n)) return "bad baud";
        *held=r->core.out.baud==n; return 0;
    }
    if(!strcmp(what,"expect") && count==4 && !strcmp(word[2],"can_damaged")) {
        if(!value(word[3],10,65535,&n)) return "0 to 65535";
        *held=r->core.bus_bad==n; return 0;
    }
    if(!strcmp(what,"panel") && count==4) {
        if(!value(word[2],10,PANEL_ROWS-1,&k) || !value(word[3],10,255,&n)) return "row and level";
        r->in.panel[k]=(uint8_t)n; return 0;
    }
    if(count==3 && (!strcmp(what,"light") || !strcmp(what,"knob"))) {
        if(!value(word[2],10,255,&n)) return "0 to 255";
        if(what[0]=='l') r->in.light=(uint8_t)n;
        else r->in.knob=(uint8_t)n;
        return 0;
    }
    if(count==4 && !strcmp(what,"expect") && !strcmp(word[2],"vcom")) {
        if(!value(word[3],10,100,&n)) return "0 to 100";
        *held=r->core.out.vcom==n; return 0;
    }
    if(!strcmp(what,"supply") && count==3) { if(!value(word[2],10,255,&n)) return "0 to 255"; r->in.supply=(uint8_t)n; r->in.supply_sampled=true; return 0; }
    if(!strcmp(what,"host_armed") && count==3) return flag(word[2],&r->in.host_armed) ? 0 : "on or off";
    if(!strcmp(what,"bus_wake") && count==3) return flag(word[2],&r->in.bus_wake) ? 0 : "on or off";
    if(!strcmp(what,"expect") && count==4 && !strcmp(word[2],"ipm")) {
        for(unsigned i=0;i<sizeof ipm_names/sizeof *ipm_names;++i)
            if(!strcmp(word[3],ipm_names[i])) { *held=r->core.pm.logical==i; return 0; }
        return "unknown ipm state";
    }
    if(!strcmp(what,"steering") && count==4) {
        if(!value(word[2],10,CHANNELS-1,&k) || !value(word[3],10,255,&n)) return "channel and level";
        r->in.steering[k]=(uint8_t)n; return 0;
    }
    if(!strcmp(what,"reset") && count==2) {
        /* Settings survive as they do in flash. Inputs belong to the outside world. */
        Settings kept=r->core.set; uint32_t now=r->core.now;
        core_init(&r->core,&kept,"scenario");
        r->core.now=now; r->core.since=now;
        r->core.pm.sec_at=now; r->core.pm.trend_at=now;
        r->alive_at=now; r->length=r->answered=r->bus_sent_len=0;
        say(r,"reset"); return 0;
    }
    if(!strcmp(what,"expect") && count==4 && !strcmp(word[2],"power")) {
        for(unsigned i=0;i<sizeof phases/sizeof *phases;++i)
            if(!strcmp(word[3],phases[i])) { *held=r->core.power==(Power)i; return 0; }
        return "unknown power state";
    }
    if(!strcmp(what,"expect") && count==4) {
        unsigned level=line_of(r,word[2]);
        if(level==UINT_MAX) return "unknown line";
        if(!strcmp(word[3],"released")) { *held=level==PIN_RELEASED; return 0; }
        bool on;
        if(!flag(word[3],&on)) return "on, off or released";
        *held=level==(on ? PIN_HIGH : PIN_LOW); return 0;
    }
    return "unknown command";
}
bool scenario_run(const char *text, ScenarioPrint print, void *context) {
    Run *r=calloc(1,sizeof *r);
    if(!r) return false;
    r->print=print; r->context=context;
    r->in=(Inputs){.supply=255,.light=255,.panel={255,255},.knob=255,.steering={255,255,255,255,255,255}};
    core_init(&r->core,0,"scenario");
    bool good=true; unsigned number=0, checks=0;
    while(*text && good) {
        char line[LINE], shown[LINE], *word[WORDS], message[LINE*2];
        size_t size=strcspn(text,"\n");
        ++number;
        const char *reason=size<LINE ? 0 : "line too long";
        unsigned count=0;
        if(!reason) {
            memcpy(line,text,size); line[size]=0;
            line[strcspn(line,"#\r")]=0;
            (void)snprintf(shown,sizeof shown,"%s",line);
            for(char *at=line;*(at+=strspn(at," \t")) && count<WORDS;) {
                word[count++]=at; at+=strcspn(at," \t");
                if(*at) *at++=0;
            }
        }
        text+=size+(text[size]=='\n');
        if(!reason && !count) continue;
        unsigned long at=0; bool held=true;
        if(!reason && (count<2 || count==WORDS)) reason="time and command";
        if(!reason && !value(word[0],10,LIMIT,&at)) reason="bad time";
        if(!reason && at<r->core.now) reason="time goes back";
        if(!reason) {
            while(r->core.now<at) tick(r);
            bool check=!strcmp(word[1],"expect");
            if(!check) { char *body=shown+strspn(shown," \t"); body+=strcspn(body," \t"); say(r,body+strspn(body," \t")); }
            checks+=check;
            reason=execute(r,word,count,&held);
            if(!reason && !held) reason="expectation failed";
            /* Each expectation about traffic looks back to the last thing that was done. */
            if(!reason && !check && strcmp(word[1],"trace")) {
                r->length=r->answered=r->bus_sent_len=0;
                if(r->trace_audio) audio_edges(r,false);
            }
        }
        if(reason) {
            (void)snprintf(message,sizeof message,"line %u: %s (power %s)",number,reason,phases[r->core.power]);
            say(r,message); good=false;
        }
    }
    char message[64];
    (void)snprintf(message,sizeof message,"%s, %u checks",good ? "passed" : "FAILED",checks);
    say(r,message);
    free(r);
    return good && checks>0;
}
