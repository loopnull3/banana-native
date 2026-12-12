# Minecraft for Nintendo Switch (`0100D71004694000`)

Update 1.26.62 (`v10747904`), Nintendo SDK 20.5.14. Mojang's Bedrock edition on RenderDragon, which renders with **Vulkan**, not NVN, and FMOD. The host loads `main` and `sdk` and supplies Vulkan in place of `subsdk0` (the SDK's Vulkan loader on NVIDIA's driver). The base game is untested.

**Android (current): ported from upstream nxnative `43ff3b7`. The first run on a phone (Galaxy Z Flip5, Turnip) crashed in `sdk` in the first calls of `nnMain`, before any frame ([SDK calls upstream takes over that read a null service object here](../../../docs/reference/services.md#sdk-calls-upstream-takes-over-that-read-a-null-service-object-here)); the calls upstream takes over and this tree did not are now taken over, not yet run.** The profile and the measurements below are upstream's (seedds/nxnative), from the Mac, where the title panorama, the first-run dialog and a local world run. On Android the game's Vulkan calls go to the phone's driver through the guest Vulkan layer ([Guest Vulkan passed through to the device's driver](../../../docs/reference/rendering.md#guest-vulkan-passed-through-to-the-devices-driver-android)), as Super Mario Galaxy's do. `readiness.tsv` has the `bring-up` status, so the launcher's readiness check warns that the game is still being brought up on Android. Links to reference entries this tree does not have go to upstream.

## What it needs

| Setting | Where | Why |
|---|---|---|
| `modules main sdk` | [`game.tsv`](game.tsv) | RenderDragon finds `vkGetInstanceProcAddr` through `nn::ro::LookupSymbol`, then asks for every other Vulkan function by name; the host answers both ([Vulkan functions looked up by name](../../../docs/reference/rendering.md#vulkan-functions-looked-up-by-name-android)) |
| 5 GB block: `mem_reserve 0x140000000`, `mem_alias 0x118000000`, `mem_stack 0x10000000`, `app_pool 0xCD500000` | `game.tsv` | the game maps memory in the alias region (upstream's Mac measurement; not measured on a phone) |
| `sys_resource 0x1000000` | `game.tsv` | the NPDM declares 16 MiB of system resource |
| `shader_note` "no NVN shaders" | `game.tsv` | the game creates its SPIR-V modules itself (RenderDragon's materials in `renderer/materials/*.material.bin`, built-in ones in `main`); on Android they go to the driver, so Prepare builds no NVN library |
| `pad_layout full` | `game.tsv` | the iPhone's virtual gamepad: moving with the left stick and looking with the right |

No rewriter patch and no host rule is specific to this game.

## Vulkan

- RenderDragon does not import the Vulkan entry points: it looks up `vkGetInstanceProcAddr` by name through `nn::ro::LookupSymbol`, which on Horizon finds it in `subsdk0`. The host does not load that module, so the lookup answers with the host's own definition of a Vulkan name ([Vulkan functions looked up by name](../../../docs/reference/rendering.md#vulkan-functions-looked-up-by-name-android)).
- 1.26.62 also asks by name for the extended image-format and surface queries, `vkGetDeviceQueue2` and `vkCmdPipelineBarrier2`. The guest layer has the first three; `vkCmdPipelineBarrier2` goes to the driver as it is (Vulkan 1.3, whose synchronization2 the replay's device enables).
- On the Mac, upstream fixed the game's unsigned bone indices, resource tables longer than 24 entries and partial attachment clears in its Vulkan-on-Metal layer ([RenderDragon's unsigned bone indices](https://github.com/seedds/nxnative/blob/43ff3b7906a5ae50da814c356bb4013a167a0115/docs/reference/rendering.md#renderdragons-unsigned-bone-indices), [Vulkan shader resource tables truncated](https://github.com/seedds/nxnative/blob/43ff3b7906a5ae50da814c356bb4013a167a0115/docs/reference/rendering.md#vulkan-shader-resource-tables-truncated), [Vulkan partial attachment clears](https://github.com/seedds/nxnative/blob/43ff3b7906a5ae50da814c356bb4013a167a0115/docs/reference/rendering.md#vulkan-partial-attachment-clears-skipped)). On Android these reach the phone's driver as the game made them: a `R16_UINT` attribute is zero-extended by the fetch, descriptor sets are the driver's, and clears are `vkCmdClearAttachments`. Not yet seen on a phone.
- Upstream's notes on this build (main `84306c1f3543e39becef959079766644`): its graphics modes 1 (Vibrant Visuals, deferred) and 2 (RTX) are rejected before the framebuilder, so only the forward renderer runs; the menu-to-world route cleared full 1920x1080 rectangles only.

## Found on this game

- [Vulkan functions looked up by name](../../../docs/reference/rendering.md#vulkan-functions-looked-up-by-name-android): on Android, the host's `nn::ro::LookupSymbol` answers `vkGetInstanceProcAddr` from the guest Vulkan layer.
- [SDK calls upstream takes over that read a null service object here](../../../docs/reference/services.md#sdk-calls-upstream-takes-over-that-read-a-null-service-object-here): the first phone run read a null service object in `sdk` at boot (`pc=sdk+0x3bf1dc`); which call it was is open.
- Upstream: [RenderDragon material shaders](https://github.com/seedds/nxnative/blob/43ff3b7906a5ae50da814c356bb4013a167a0115/docs/reference/shaders.md#renderdragon-material-shaders) (1,784 unique graphics and 44 compute modules, 11 of them built into `main`) and [Distributing branch hops between patch areas](https://github.com/seedds/nxnative/blob/43ff3b7906a5ae50da814c356bb4013a167a0115/docs/reference/rewriter.md#distributing-branch-hops-between-patch-areas), which this tree's rewriter has (`dm/tools/patch_nso.py`, GAP).

## Open
- Which SDK call the first phone run's crash was in (`sdk+0x3bf1dc`, through `sdk+0x1ceac0`): the next crash report's `crash symbols` line names it.

- A run on a phone, on the system driver and on Turnip: the title, a local world, frame rate and memory.
- Online services are unverified (the host is offline).
