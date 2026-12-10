package com.chua.tinypinyin.support;

import com.chua.ast.support.annotation.AutoSpi;
import com.chua.common.support.language.pinyin.Pinyin;
import com.chua.common.support.language.pinyin.PinyinFactory;
import com.chua.common.support.language.pinyin.PinyinItem;
import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.spi.annotations.Spi;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 基于 TinyPinyin（Java 移植版）的拼音转换实现。
 *
 * <p>通过 {@link Spi} 注册别名 {@code tiny}，配合 {@link AutoSpi} 在编译期生成
 * {@code META-INF/extensions/com.chua.common.support.language.pinyin.PinyinFactory}
 * SPI 索引，使 {@link PinyinFactory#getDefault()} 能够加载本实现。</p>
 *
 * <p>转换规则：逐字符处理输入字符串，每个中文字符调用 TinyPinyin 引擎得到无音调拼音
 * （引擎输出大写，按契约统一转小写），组装为一个 {@link Pinyin}；非中文字符直接以其自身
 * 作为拼音项，保证 {@code transferSplit} 对混合字符串输出可读结果。TinyPinyin 引擎不提供
 * 声调信息，因此 {@link PinyinItem#mark()} 恒为 {@code null}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi({"tiny"})
@AutoSpi(value = "com.chua.common.support.language.pinyin.PinyinFactory")
public class TinyPinyinFactory implements PinyinFactory {

    @Override
    public List<Pinyin> transfer(String word) {
        if (word == null || word.isEmpty()) {
            return Collections.emptyList();
        }
        List<Pinyin> result = new ArrayList<>(word.length());
        for (int i = 0; i < word.length(); i++) {
            result.add(transferChar(word.charAt(i)));
        }
        return result;
    }

    /**
     * 转换单个字符。
     *
     * <p>中文字符经 TinyPinyin 引擎转换为无音调拼音并组装为拼音项；
     * 非中文字符以其自身作为拼音项，避免出现空拼音。</p>
     *
     * @param c 待转换的字符
     * @return 该字符对应的拼音结果
     */
    private static Pinyin transferChar(char c) {
        String text = String.valueOf(c);
        if (!com.github.promeg.pinyinhelper.Pinyin.isChinese(c)) {
            return new Pinyin(text, text);
        }
        String pinyin = com.github.promeg.pinyinhelper.Pinyin.toPinyin(c);
        if (pinyin == null || pinyin.isEmpty()) {
            return new Pinyin(text, text);
        }
        // TinyPinyin 引擎输出大写拼音，契约约定小写拼写，统一转小写
        String lower = pinyin.toLowerCase();
        List<PinyinItem> items = Wraps.list();
        items.add(new PinyinItem(lower, text, lower.substring(0, 1), null));
        return new Pinyin(text, items);
    }
}
