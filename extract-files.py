#!/usr/bin/env -S PYTHONPATH=../../../tools/extract-utils python3
#
# SPDX-FileCopyrightText: The LineageOS Project
# SPDX-License-Identifier: Apache-2.0
#

from os import path

from extract_utils.main import (
    ExtractUtils,
    ExtractUtilsModule,
)
from extract_utils.tools import android_root


# Each tablet ships its own build of the app; both share this tree and one
# vendor repository, one subdirectory per device.
def zuicamera_module(device: str) -> ExtractUtilsModule:
    module = ExtractUtilsModule(
        device,
        'lenovo',
        device_rel_path='device/lenovo/zuicamera',
        skip_main_proprietary_file=True,
    )
    module.vendor_rel_path = path.join('vendor', 'lenovo', 'zuicamera', device)
    module.vendor_path = path.join(android_root, module.vendor_rel_path)
    module.vendor_rro_path = path.join(module.vendor_path, 'rro_overlays')
    module.add_proprietary_file(f'proprietary-files-{device}.txt')
    return module


if __name__ == '__main__':
    utils = ExtractUtils(
        zuicamera_module('baldur'),
        [zuicamera_module('wuji')],
    )
    utils.run()
