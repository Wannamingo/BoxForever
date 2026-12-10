# BoxForever diagnostics

Run `xboxrun` on an ARM64 Android test device with a separate test HDD. Use the same game edition, settings, and initial HDD contents for comparisons. Paths are local to the device.

## Input

```sh
xboxrun game.xiso.iso hdd=qa-hdd loadstate=slot.hxs recordinput=scene.input frames=120
xboxrun game.xiso.iso hdd=qa-hdd loadstate=slot.hxs replayinput=scene.input capture=120 frames=120
```

The recording stores the XID reports each Xbox controller port delivered and their guest vblank offsets. Its header identifies the disc, executable, RAM and starting state. Start both runs from the same checkpoint or give both runs a cold start. A live run can record via `NC_PAD_RECORD` in the Android debug environment.

## NV2A

```sh
xboxrun game.xiso.iso hdd=qa-hdd loadstate=slot.hxs gpucap=scene.bfgpu gpuframe=30 capture=30 frames=30
xboxrun gpureplay=scene.bfgpu capture=30 gpuinspect
xboxrun gpureplay=scene.bfgpu capture=30 gpudraw=250 gpuskip=242 gpuinspect=160,100
```

The capture contains the command prefix from graphics device creation through swap 30, plus uploaded data referenced by those commands. Starting near the scene with `loadstate=` reduces capture size. The format is for local QA and is tied to this renderer build. Capture ends at the requested swap or fails if it exceeds 512 MiB or needs direct guest-memory rendering. Use a fresh output name each time.

A live run can capture via `NC_GPU_CAPTURE` and `NC_GPU_FRAME` in the Android debug environment.

Replay uses the selected Vulkan driver and the captured render scale. `gpudraw=` keeps the first N draws in the selected swap and `gpuskip=` omits one draw by its one-based index. `capture=` writes a PNG into `frames/`. `gpuinspect` writes render targets under `HAKUX_NATIVE_BASE/hle_shadow`. Add a pixel coordinate and optionally a surface ID to log colour, depth and stencil after each matching draw at that pixel.

## APU

```sh
xboxrun game.xiso.iso hdd=qa-hdd loadstate=slot.hxs replayinput=scene.input apudiag=apu.csv frames=120
```

Use `NC_APU_TIMELINE` in the Android debug environment to include AAudio callbacks. The CSV timestamps are monotonic host nanoseconds. The vblank column aligns the trace with input and graphics. The `dropped` row counts events lost when the writer falls behind.

| Event | a | b | c |
|---|---|---|---|
| `voice_on`, `voice_off`, `voice_release` | Voice | 0 | 0 |
| `ssl_next` | Voice | Previous list | Next list |
| `ssl_empty` | Voice | List | Persistent |
| `notifier` | Voice | Notifier slot | Status |
| `irq` | Asserted | Interrupt status | Interrupt mask |
| `apu_isr_begin` | Interrupt object | Guest handler | IRQL |
| `dpc_begin` | DPC object | Guest routine | Previous IRQL |
| `wait_begin`, `wait_timeout` | Guest thread | First waited object | Number of objects |
| `wait_end` | Guest thread | Signalled object | Returned index |
| `host_wait_begin`, `host_wait_end` | Guest thread | Status on completion | 0 |
| `pcm` | Stereo frames produced | Peak sample | FIFO frames before enqueue |
| `audio_short` | Requested frames | Supplied frames | Remaining FIFO frames |
