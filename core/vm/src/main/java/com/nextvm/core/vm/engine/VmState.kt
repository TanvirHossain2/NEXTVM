package com.nextvm.core.vm.engine

/**
 * Represents the current state of the QEMU virtual machine.
 * Values must match native constants in qemu_bridge.h.
 */
enum class VmState(val code: Int) {
    /** VM is not running */
    STOPPED(0),

    /** VM is initializing (preparing QEMU arguments) */
    STARTING(1),

    /** Guest OS kernel is booting */
    BOOTING(2),

    /** Guest OS is fully running and ready for apps */
    RUNNING(3),

    /** VM is paused (frozen) */
    PAUSED(4),

    /** VM encountered an error */
    ERROR(5);

    companion object {
        fun fromCode(code: Int): VmState =
            entries.find { it.code == code } ?: ERROR
    }
}
