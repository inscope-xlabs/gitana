# Launcher icons

The debug and release APK workflows (`Build Debug APK`, `Build Release APK`) replace the project's launcher
icons with the ones on the orphan branch `assets/launcher-icons`, if that branch exists. Nothing is committed
back; the icons are placed in the build's working tree only. Without the branch, the icons already in
`app/src/main/res` are used.

## Branch layout

```
res/mipmap-mdpi/ic_launcher.png                  48 x 48
res/mipmap-mdpi/ic_launcher_round.png            48 x 48 (optional but recommended)
res/mipmap-mdpi/ic_launcher_adaptive_back.png    108 x 108
res/mipmap-mdpi/ic_launcher_adaptive_fore.png    108 x 108 (artwork inside the central 66 x 66)
...same four files in hdpi (72/162), xhdpi (96/216), xxhdpi (144/324), xxxhdpi (192/432)
res/mipmap-anydpi-v26/ic_launcher.xml            adaptive-icon: @mipmap/ic_launcher_adaptive_back / _fore
res/mipmap-anydpi-v26/ic_launcher_round.xml
play_store_512.png                               512 x 512
1024.png                                         1024 x 1024
```

The workflow fails if a density folder, `ic_launcher*.png`, the adaptive layers or either XML is missing.
Sizes are in pixels. The two `anydpi-v26` XML files must point at the `ic_launcher_adaptive_*` mipmaps.

## Creating the branch (once)

```
git switch --orphan assets/launcher-icons
# copy the res/ folder, play_store_512.png and 1024.png into the repository root
git add res play_store_512.png 1024.png
git commit -m "Launcher icons"
git push origin assets/launcher-icons
git switch main
```

To change the icons later, commit to that branch and re-run the workflow. `store-assets/` is produced
inside the build only.
