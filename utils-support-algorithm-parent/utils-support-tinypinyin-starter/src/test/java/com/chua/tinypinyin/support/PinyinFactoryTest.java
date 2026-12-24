package com.chua.tinypinyin.support;

import com.chua.common.support.language.pinyin.Pinyin;
import com.chua.common.support.language.pinyin.PinyinFactory;
import com.chua.common.support.language.pinyin.PinyinItem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link PinyinFactory} 门户测试。
 *
 * <p>被测能力是「汉字转拼音」，门户即 SPI 接口 {@link PinyinFactory}：全部断言都经
 * {@link PinyinFactory#getDefault()} 拿到的实例完成，不直接 new 实现、也不单独测试
 * 实现内部的字符分支，保证 SPI 注册与转换规则一起被覆盖。</p>
 *
 * <p>唯一的外部不可控依赖是 TinyPinyin 引擎本身（第三方制品），测试不使用替身：
 * 词典内置在引擎 jar 内，结果稳定可复现，不需要 mock。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class PinyinFactoryTest {

    /**
     * 门户实例：每次测试都经 SPI 获取，顺带验证别名 {@code tiny} 可解析。
     */
    private final PinyinFactory factory = PinyinFactory.getDefault();

    @Test
    @DisplayName("默认实例来自 tiny 别名并产出真实拼音")
    void defaultFactoryComesFromTinyAlias() {
        assertNotNull(factory, "PinyinFactory.getDefault() 必须命中 tiny 别名");
        assertInstanceOf(TinyPinyinFactory.class, factory, "tiny 别名必须绑定 TinyPinyin 实现");
        assertEquals("zhong guo", factory.transferSplit("中国"), "默认实例必须按契约输出小写空格分隔拼音");
    }

    @Test
    @DisplayName("单个汉字产出一个小写无音调拼音项")
    void transferProducesLowercaseSyllable() {
        List<Pinyin> result = factory.transfer("中");
        assertEquals(1, result.size());
        Pinyin pinyin = result.getFirst();
        assertEquals("中", pinyin.getWord());
        assertEquals("zhong", pinyin.getPinyin(), "契约约定小写拼音，引擎返回的大写必须被规范化");
        assertEquals("z", pinyin.getFirst());
        assertEquals(1, pinyin.getItems().size());

        PinyinItem item = pinyin.getItems().getFirst();
        assertEquals("zhong", item.name());
        assertEquals("中", item.word());
        assertEquals("z", item.first());
        assertNull(item.mark(), "TinyPinyin 不提供声调信息，mark 必须为 null");
    }

    @Test
    @DisplayName("多字词逐字拆分并用空格连接")
    void transferSplitsWordWithSpaces() {
        assertEquals("zhong guo", factory.transferSplit("中国"));
        assertEquals("zhu ge liang", factory.transferSplit("诸葛亮"));
        assertEquals(3, factory.transfer("诸葛亮").size(), "每个汉字对应一个 Pinyin");
    }

    @Test
    @DisplayName("非中文字符原样保留且不产生空拼音")
    void transferKeepsNonChineseChars() {
        assertEquals("a zhang 3", factory.transferSplit("a张3"));

        List<Pinyin> result = factory.transfer("a张3");
        assertEquals(3, result.size());
        assertEquals("a", result.get(0).getPinyin());
        assertEquals("zhang", result.get(1).getPinyin());
        assertEquals("3", result.get(2).getPinyin());
    }

    @Test
    @DisplayName("空输入返回空结果而不是空指针")
    void transferReturnsEmptyForBlankInput() {
        assertTrue(factory.transfer((String) null).isEmpty());
        assertTrue(factory.transfer("").isEmpty());
        assertTrue(factory.transfer(new String[0]).isEmpty());
        assertNull(factory.first(""));
        assertEquals("", factory.transferSplit(""));
    }

    @Test
    @DisplayName("批量转换取每个词的首字拼音")
    void batchTransferUsesHeadSyllableOfEachWord() {
        List<Pinyin> batch = factory.transfer(new String[]{"中国", "人民"});
        assertEquals(2, batch.size(), "批量入口每个词只取首个拼音项");
        assertEquals("zhong", batch.get(0).getPinyin());
        assertEquals("ren", batch.get(1).getPinyin());
        assertEquals("zhongren", factory.transferSplit(new String[]{"中国", "人民"}));
    }
}
