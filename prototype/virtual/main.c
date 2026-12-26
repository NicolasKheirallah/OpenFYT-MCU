#include "board.h"

typedef struct {
    uint32_t request, tick, kind, token, args[VIRTUAL_ARGS];
    uint32_t response[VIRTUAL_REPLY_WORDS];
    uint32_t completed;
} Mailbox;

volatile Mailbox mailbox;

/* Startup code leaves this section alone, so it survives a reset without power loss. */
__attribute__((section(".noinit"))) static Retained retained;

/* Invented storage device. It exists only in the emulator. */
typedef struct {
    uint32_t command, slot, index, value, result;
    uint32_t reserved[59];
    uint32_t data[POLICY_SLOTS][POLICY_WORDS];
} StorageDevice;
#define DEVICE ((volatile StorageDevice *)UINT32_C(0x30100000))
enum { DEVICE_ERASE = 1, DEVICE_PROGRAM = 2, DEVICE_DONE = 1 };

static bool device_read(void *context, unsigned slot, unsigned index, uint32_t *value)
{
    (void)context;
    *value = DEVICE->data[slot][index];
    return true;
}

static bool device_run(uint32_t command, unsigned slot, unsigned index, uint32_t value)
{
    DEVICE->slot = slot;
    DEVICE->index = index;
    DEVICE->value = value;
    DEVICE->command = command;
    return DEVICE->result == DEVICE_DONE;
}

static bool device_erase(void *context, unsigned slot)
{
    (void)context;
    return device_run(DEVICE_ERASE,slot,0,0);
}

static bool device_program(void *context, unsigned slot, unsigned index, uint32_t value)
{
    (void)context;
    return device_run(DEVICE_PROGRAM,slot,index,value);
}

static const PolicyStorage device = {0, device_read, device_erase, device_program};

/* Runner pauses the virtual processor at this instruction, then supplies one request. */
__attribute__((noinline)) void idle_checkpoint(void)
{
    __asm__ volatile ("nop" ::: "memory");
}

void virtual_main(void)
{
    virtual_reset(&device,&retained);
    for (;;) {
        idle_checkpoint();
        uint32_t seq = mailbox.request;
        if (seq != mailbox.completed) {
            virtual_event(mailbox.tick,mailbox.kind,mailbox.token,mailbox.args,mailbox.response);
            mailbox.completed = seq;
        }
    }
}
