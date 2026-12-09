#!/usr/bin/env -S PYTHONPATH=../../../tools/extract-utils python3
#
# SPDX-FileCopyrightText: The LineageOS Project
# SPDX-License-Identifier: Apache-2.0
#

from os import path

from extract_utils.fixups_blob import (
    blob_fixup,
    blob_fixups_user_type,
)
from extract_utils.main import (
    ExtractUtils,
    ExtractUtilsModule,
)
from extract_utils.tools import android_root

PATCHES = 'blob-patches/ZuiCamera'


def zuicamera_fixups(*device_patches: str) -> blob_fixups_user_type:
    fixup = blob_fixup().apktool_unpack(PATCHES).patch_dir(PATCHES)
    for patches in device_patches:
        fixup = fixup.patch_dir(patches)
    return {
        'system/priv-app/ZuiCamera/ZuiCamera.apk': fixup
            .apktool_pack()
            .stripzip(),
    }  # fmt: skip


# Each tablet ships its own build of the app; both share this tree and one
# vendor repository, one subdirectory per device.
def zuicamera_module(device: str, *device_patches: str) -> ExtractUtilsModule:
    module = ExtractUtilsModule(
        device,
        'lenovo',
        device_rel_path='device/lenovo/zuicamera',
        blob_fixups=zuicamera_fixups(*device_patches),
        skip_main_proprietary_file=True,
    )
    module.vendor_rel_path = path.join('vendor', 'lenovo', 'zuicamera', device)
    module.vendor_path = path.join(android_root, module.vendor_rel_path)
    module.vendor_rro_path = path.join(module.vendor_path, 'rro_overlays')
    module.add_proprietary_file(f'proprietary-files-{device}.txt')
    return module


if __name__ == '__main__':
    utils = ExtractUtils(
        zuicamera_module('baldur', 'blob-patches/ZuiCamera-baldur'),
        [zuicamera_module('wuji', 'blob-patches/ZuiCamera-wuji')],
    )
    utils.run()
