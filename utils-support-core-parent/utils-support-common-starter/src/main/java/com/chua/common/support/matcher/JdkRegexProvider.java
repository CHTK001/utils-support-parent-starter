package com.chua.common.support.matcher;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.spi.annotations.SpiDefault;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 基于 JDK {@link Pattern} 的默认正则实现。
 *
 * <p>零外部依赖，任何宿主都可用；{@link RegexFlags} 的位值与 JDK 标志位一一对齐，
 * 故 {@link #compile(String, int)} 直接透传给 {@link Pattern#compile(String, int)}。</p>
 *
 * <p>编译句柄 {@link JdkCompiledRegex} 内部只持有不可变的 {@link Pattern}，
 * 匹配 / 查找 / 替换都按调用创建新的 {@link Matcher}，因此可被多线程并发使用。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("jdk")
@SpiDefault
public class JdkRegexProvider implements RegexProvider {

    @Override
    public CompiledRegex compile(String pattern) {
        return new JdkCompiledRegex(pattern, Pattern.compile(pattern));
    }

    @Override
    public CompiledRegex compile(String pattern, int flags) {
        return new JdkCompiledRegex(pattern, Pattern.compile(pattern, flags));
    }

    @Override
    public String name() {
        return "jdk";
    }

    /**
     * JDK 编译句柄
     */
    static final class JdkCompiledRegex implements CompiledRegex {

        private final String pattern;

        private final Pattern compiled;

        JdkCompiledRegex(String pattern, Pattern compiled) {
            this.pattern = pattern;
            this.compiled = compiled;
        }

        @Override
        public String pattern() {
            return pattern;
        }

        @Override
        public boolean matches(String input) {
            return compiled.matcher(input).matches();
        }

        @Override
        public boolean find(String input) {
            return compiled.matcher(input).find();
        }

        @Override
        public List<String> findAll(String input) {
            List<String> result = new ArrayList<>(8);
            Matcher matcher = compiled.matcher(input);
            while (matcher.find()) {
                result.add(matcher.group());
            }
            return result;
        }

        @Override
        public String replaceAll(String input, String replacement) {
            return compiled.matcher(input).replaceAll(replacement);
        }

        @Override
        public String[] split(String input) {
            return compiled.split(input);
        }
    }
}
