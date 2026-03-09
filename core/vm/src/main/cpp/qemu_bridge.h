#pragma once

/**
 * VM State constants (must match VmState.kt enum values)
 */
#define VM_STATE_STOPPED    0
#define VM_STATE_STARTING   1
#define VM_STATE_BOOTING    2
#define VM_STATE_RUNNING    3
#define VM_STATE_PAUSED     4
#define VM_STATE_ERROR      5
