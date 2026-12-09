#!/usr/bin/env node
/**
 * 模型权重泄漏闸门：权重文件只允许出现在 utils-support-models-parent 对应资源 jar。
 *
 * 背景（utils-support-parent-starter/AGENTS.md「模型资产归属」）：
 * `.onnx` / `.safetensors` / `.gguf` / `.pt` / `.pth` / `.ckpt` / `.pdmodel` / `.pb`
 * 等权重只允许放在 utils-support-models-parent；本仓库其它模块（starter、acceptance、
 * 测试资源）不得携带。提交前运行本脚本，输出 violations=0 才允许提交。
 *
 * 用法：node test/model-assets/check-model-assets.cjs [--root <仓库根>]
 */
'use strict';

const fs = require('fs');
const path = require('path');

const WEIGHT_EXTENSIONS = new Set([
    '.onnx',
    '.onnx_data',
    '.safetensors',
    '.gguf',
    '.pt',
    '.pth',
    '.ckpt',
    '.pdmodel',
    '.pb',
    '.extra_file',
    '.bin',
]);

// 允许出现在本仓库的非权重同名文件（词表/标签等）白名单：按文件名精确匹配
const ALLOWED_FILE_NAMES = new Set([
    'labels.txt',
    'vocab.txt',
    'classes.txt',
]);

const SKIP_DIRS = new Set([
    '.git',
    'node_modules',
    'target',
    '.vite-cache',
    '.idea',
    '.mvn',
]);

function parseArgs(argv) {
    let root = path.resolve(__dirname, '..', '..');
    for (let i = 0; i < argv.length; i++) {
        if (argv[i] === '--root' && argv[i + 1]) {
            root = path.resolve(argv[++i]);
        }
    }
    return { root };
}

function walk(dir, violations) {
    let entries;
    try {
        entries = fs.readdirSync(dir, { withFileTypes: true });
    } catch (err) {
        return;
    }
    for (const entry of entries) {
        const full = path.join(dir, entry.name);
        if (entry.isDirectory()) {
            if (SKIP_DIRS.has(entry.name)) {
                continue;
            }
            walk(full, violations);
            continue;
        }
        if (!entry.isFile()) {
            continue;
        }
        const lower = entry.name.toLowerCase();
        const ext = path.extname(lower);
        if (ALLOWED_FILE_NAMES.has(lower)) {
            continue;
        }
        if (WEIGHT_EXTENSIONS.has(ext)) {
            violations.push(full);
        }
    }
}

function main() {
    const { root } = parseArgs(process.argv.slice(2));
    if (!fs.existsSync(root)) {
        console.error('root not found: ' + root);
        process.exit(2);
    }
    const violations = [];
    walk(root, violations);

    for (const file of violations) {
        console.log('VIOLATION ' + path.relative(root, file));
    }
    console.log('');
    console.log('root=' + root);
    console.log('violations=' + violations.length);
    if (violations.length > 0) {
        console.error('');
        console.error('权重文件只允许放在 utils-support-models-parent 对应资源 jar，');
        console.error('本仓库其它模块不得携带（见 AGENTS.md「模型资产归属」）。');
        process.exit(1);
    }
}

main();
