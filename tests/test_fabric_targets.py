"""Target contracts; optionally inspect built production jars with --jars."""
import json
import os
from pathlib import Path
import sys
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[1]
VERSION = os.environ.get('RELEASE_VERSION', '1.0.0')
JARS = '--jars' in sys.argv
if JARS:
    sys.argv.remove('--jars')

# Minecraft -> (Loader, Fabric API). Verify these independently of Gradle.
TARGETS = {
    '26.2': ('0.19.3', '0.154.2'),
    '26.3': ('0.19.3', '0.163.0'),
    '26.4': ('0.20.1', '0.169.4'),
    '26.4.1': ('0.20.1', '0.170.1'),
}
PACKAGE = 'com.echubbuck.admintools'


def module(target):
    return ROOT / ('version-' + target.replace('.', '-'))


def jar_path(target):
    return module(target) / 'build/libs' / f'admintools-{target}-{VERSION}.jar'


def mixin_target(target):
    # The 26.4 family still uses the drop and chunk packet signatures from 26.3.
    return '26.2' if target == '26.2' else '26.3'


def mixin_configs(target):
    if target == '26.2':
        return ['admintools.mixins.json', 'admintools-antixray.mixins.json']
    return ['admintools-26-3.mixins.json', 'admintools-antixray-26-3.mixins.json']


def resource(target, name):
    if JARS:
        with zipfile.ZipFile(jar_path(target)) as jar:
            return json.loads(jar.read(name))
    owner = target if name == 'fabric.mod.json' else mixin_target(target)
    return json.loads((module(owner) / 'src/main/resources' / name).read_text())


class FabricTargets(unittest.TestCase):
    def test_target_contracts(self):
        properties = dict(line.strip().split(' = ', 1) for line in
                          (ROOT / 'gradle.properties').read_text().splitlines() if ' = ' in line)
        for target, (loader, api) in TARGETS.items():
            with self.subTest(target=target):
                self.assertIn(f'include("{module(target).name}")', (ROOT / 'settings.gradle').read_text())
                suffix = target.replace('.', '_')
                self.assertEqual(properties[f'minecraft_version_{suffix}'], target)
                self.assertEqual(properties[f'loader_version_{suffix}'], loader)
                self.assertEqual(properties[f'fabric_api_version_{suffix}'], f'{api}+{target}')

                data = resource(target, 'fabric.mod.json')
                self.assertEqual(data['id'], 'admintools')
                self.assertEqual(data['version'], VERSION if JARS else '${version}')
                self.assertEqual(data['environment'], 'server')
                self.assertEqual(data['entrypoints']['main'], [PACKAGE + '.AdminToolsMod'])
                self.assertNotIn('client', data['entrypoints'])
                self.assertEqual(data['depends'], {'minecraft': target, 'java': '>=25',
                                                   'fabricloader': '>=' + loader, 'fabric-api': '>=' + api})
                self.assertEqual(data['mixins'], mixin_configs(target))
                self.assertEqual(data['accessWidener'], 'admintools.accesswidener')
                if JARS:
                    self.assertNotIn('fabric-gametest', data['entrypoints'])
                    with zipfile.ZipFile(jar_path(target)) as jar:
                        names = jar.namelist()
                        self.assertFalse(any('/test/' in n or 'ItemLogicTestRunner' in n for n in names))
                        self.assertCountEqual([n for n in names if n.endswith('.mixins.json')], data['mixins'])
                        for name in ('antixray.toml', 'admintools.accesswidener',
                                     'META-INF/licenses/AntiXray-LICENSE.txt'):
                            self.assertIn(name, names)
                        self.assertTrue(any(n.startswith('META-INF/jars/toml4j') for n in names))
                else:
                    tests = ['AdminToolsGameTests', 'PermissionGameTests', 'AntiXrayGameTests']
                    if target != '26.2':
                        tests.append('AdminTools26_3GameTests')
                    if target.startswith('26.4'):
                        tests.append('AdminTools26_4GameTests')
                    self.assertEqual(data['entrypoints']['fabric-gametest'],
                                     [f'{PACKAGE}.test.{name}' for name in tests])

    def test_required_mixins(self):
        for target in TARGETS:
            for name in mixin_configs(target):
                with self.subTest(target=target, config=name):
                    config = resource(target, name)
                    self.assertTrue(config['required'])
                    self.assertEqual(config['injectors']['defaultRequire'], 1)
                    if JARS:
                        with zipfile.ZipFile(jar_path(target)) as jar:
                            for mixin in config['mixins']:
                                self.assertIn(f"{config['package'].replace('.', '/')}/{mixin}.class", jar.namelist())
                            if 'plugin' in config:
                                self.assertIn(config['plugin'].replace('.', '/') + '.class', jar.namelist())

    def test_anti_xray_is_conditional(self):
        shared = {}
        for target in TARGETS:
            with self.subTest(target=target):
                config = resource(target, mixin_configs(target)[1])
                self.assertEqual(config['plugin'], PACKAGE + '.antixray.AntiXrayMixinPlugin')
                packet = 'ClientboundLevelChunkWithLightPacketMixin' + ('' if target == '26.2' else '26_3')
                self.assertIn(packet, config['mixins'])
                shared[target] = set(config['mixins']) - {packet}
                self.assertEqual(shared[target], shared['26.2'])

    def test_inventory_mixins(self):
        for target in TARGETS:
            with self.subTest(target=target):
                mixin = 'PlayerItemMixin' + ('' if target == '26.2' else '26_3')
                config = resource(target, mixin_configs(target)[0])
                self.assertIn('QuickCraftMixin', config['mixins'])
                self.assertIn('ResultSlotMixin', config['mixins'])
                self.assertIn(mixin, config['mixins'])
                source = module(mixin_target(target)) / 'src/main/java/com/echubbuck/admintools/mixin'
                prediction = '' if target == '26.2' else 'Lnet/minecraft/util/Prediction;'
                descriptor = ('drop(Lnet/minecraft/world/item/ItemStack;Z' + prediction
                              + ')Lnet/minecraft/world/entity/item/ItemEntity;')
                self.assertIn(descriptor, (source / f'{mixin}.java').read_text())


if __name__ == '__main__':
    unittest.main()
