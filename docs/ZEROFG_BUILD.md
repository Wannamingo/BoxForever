# Building with ZeroFG

The optional Android ZeroFG adapter uses the ZeroFG source in Orion beta.4, commit
`ed1d2af9e0b6d1ee12e791f6b0b49befa54a4d67`. The [upstream directory](https://github.com/GunaCharanTeja/Orion/tree/ed1d2af9e0b6d1ee12e791f6b0b49befa54a4d67/app/src/main/cpp/zerofg)
contains the headers, sources and prebuilt shaders. Set the native CMake cache entry
`HAKUX_ZEROFG_DIR` to that directory. Package the resulting ARM64 core and pass
`-PboxForeverFrameGenerationRelease=true` to Gradle for a release with the pause menu toggle
and upstream attribution. The toggle starts disabled in every game session.
