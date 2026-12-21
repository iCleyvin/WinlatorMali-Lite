# DXVK 1.10.3-mali

The `1.10.3-mali` choice in a container's DXVK version is stock **DXVK 1.10.3** by Philip Rebohle and the DXVK
contributors ([doitsujin/dxvk](https://github.com/doitsujin/dxvk), zlib licence) with our changes to the **32-bit
Direct3D 9** library only (`syswow64/d3d9.dll`). Every other file is the same as in `dxvk-1.10.3`.

What changes, aimed at Mali GPUs (measured on a Mali-G57 MC2 at 854×480):

- **Pass overlap**: lets geometry for the next render pass be prepared while the previous one is drawn.
- **Fewer pass breaks**: keeps the colour image bound when a game briefly turns its writes off, instead of ending
  the render pass.
- **Occlusion memory**: when an occlusion query is still pending, answers with the last result of that same box
  instead of waiting for the GPU (Unreal Engine 3 games ask a lot of them).

In Brothers: A Tale of Two Sons this took the village scene from 15.7 to 19.6 fps on that phone, with the same image.
It adds **no frame rate limit**. Each change can be turned off by putting a `dxvk-pova.cfg` file next to the game's
`.exe` with, for example, `solapa=0 funde=0 recuerda=0` (`stats=1` writes `dxvk-pova.log`).

Build: `./build.sh` (git and Docker). `parche.py` applies the changes to the DXVK 1.10.3 source.
