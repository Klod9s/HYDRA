# Kernel knowledge base (A0)

HYDRA displays offline explanations next to supported tuning labels. The label/chevron expands and collapses the explanation; the value area remains the existing kernel control. Each entry contains an explanation, general recommendation, and trade-offs. No default field, root reads, writes, timers, or background services are added. The advice is not a measured device-specific Advisor verdict.

## Reference basis

- [Linux CPUFreq](https://docs.kernel.org/admin-guide/pm/cpufreq.html), [schedutil](https://docs.kernel.org/scheduler/schedutil.html), [utilization clamps](https://docs.kernel.org/scheduler/sched-util-clamp.html).
- [Linux VM sysctls](https://docs.kernel.org/admin-guide/sysctl/vm.html), [ZRAM](https://docs.kernel.org/admin-guide/blockdev/zram.html), [KSM](https://docs.kernel.org/admin-guide/mm/ksm.html).
- [Block queue sysfs](https://docs.kernel.org/block/queue-sysfs.html), [BFQ](https://docs.kernel.org/block/bfq-iosched.html), [deadline](https://docs.kernel.org/block/deadline-iosched.html).
- [TCP sysctls](https://docs.kernel.org/networking/ip-sysctl.html).
- [Pixel coral init configuration](https://android.googlesource.com/device/google/coral/+/444d3aededd83f1504e7998ba4ed5e732644265b/init.hardware.rc) and [Pixel crosshatch init configuration](https://android.googlesource.com/device/google/crosshatch/+/bb4f46995a3cc081d60c5c8e492b8d8dc671e609/init.hardware.rc): examples of 128 KiB read-ahead and swappiness 100.
- [Pixel coral queue depth example](https://android.googlesource.com/device/google/coral/+/3a17be896072915581347042555b0a51ecde1096/init.hardware.rc).
- [Qualcomm-derived governor example](https://android.googlesource.com/kernel/msm.git/+/3b2b7d4d307027496f184328372afc696e01e848/kernel/sched/cpufreq_schedutil.c): hispeed load 90 in that branch.

Numerical values are examples or conservative general starting points, not a census of manufacturer practices. Vendor-specific WALT, display, audio, boost, thermal and charging interfaces can differ; preserve the vendor configuration unless the exact driver and measured workload justify a change. Never bypass thermal or security protections. Text is original guidance, not copied code.

## Validation

Run the unit tests, lint and release build. On a rooted device, test label and chevron expansion, value selection, pending Apply/Restore, automatic mode, governor and scheduler gears, long labels, scroll/refresh, and both existing monochrome themes. Verify expansion does not issue root requests or alter pending settings.
