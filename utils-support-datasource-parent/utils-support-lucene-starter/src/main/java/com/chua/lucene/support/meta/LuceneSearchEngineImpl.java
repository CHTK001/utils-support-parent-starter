package com.chua.lucene.support.meta;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.datasource.meta.SearchEngine;
import com.chua.common.support.lang.datasource.meta.model.SearchFieldDef;
import com.chua.common.support.lang.datasource.meta.model.SearchIndexDef;
import com.chua.common.support.utils.StringUtils;
import com.chua.lucene.support.engine.LuceneEngine;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.FieldInfo;
import org.apache.lucene.index.FieldInfos;
import org.apache.lucene.store.Directory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Lucene 搜索引擎实现，基于 {@link LuceneEngine} 的真实索引目录做索引元数据管理。
 *
 * <p>索引名与 Lucene 引擎的表名（索引目录名）一一对应：
 * {@link #listIndexes()} 合并「引擎已打开目录」与「磁盘子目录」；{@link #getIndex(String)}
 * 返回「已声明字段（{@link #createIndex} 登记）∪ 已落盘字段」；{@link #deleteIndex(String)}
 * 关闭并移除引擎目录，文件形态同时物理删除子目录；{@link #getClient()} 返回 Lucene 引擎。 </p>
 *
 * <p><b>类型口径</b>：Lucene 不在索引里保存字段类型，因此只有 {@code createIndex} 声明的字段
 * 能回读精确类型；未声明但已落盘的字段按 `FieldInfo` 尽力推断（有 point/docvalues 数值即
 * {@code number}，其余 {@code text}），不假装能区分 int/long/double。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
public class LuceneSearchEngineImpl implements SearchEngine {

    /** 未声明字段的数值类型占位（Lucene 不保存具体数值宽度）。 */
    private static final String TYPE_NUMBER = "number";

    /** 未声明字段的文本类型占位。 */
    private static final String TYPE_TEXT = "text";

    /** 引擎实例。 */
    private final LuceneEngine engine;

    /**
     * 构造方法。
     *
     * @param engine Lucene 引擎实例，不能为空
     * @throws IllegalArgumentException engine 为空时抛出
     */
    public LuceneSearchEngineImpl(LuceneEngine engine) {
        if (engine == null) {
            throw new IllegalArgumentException("Lucene 引擎不能为空");
        }
        this.engine = engine;
    }

    @Override
    public String type() {
        return "lucene";
    }

    @Override
    public List<String> listIndexes() {
        Set<String> names = new LinkedHashSet<>(engine.listIndexNames());
        Path root = engine.getIndexPath();
        if (root != null && Files.isDirectory(root)) {
            try (Stream<Path> stream = Files.list(root)) {
                stream.filter(Files::isDirectory)
                        .map(p -> p.getFileName().toString())
                        .forEach(names::add);
            } catch (IOException e) {
                throw new IllegalStateException("列出 Lucene 索引目录失败: " + root, e);
            }
        }
        List<String> result = new java.util.ArrayList<>(names);
        result.sort(null);
        return result;
    }

    @Override
    public SearchIndexDef getIndex(String indexName) {
        String name = requireIndexName(indexName);
        Directory directory = engine.getIndexDirectory(name);
        if (directory == null && !onDisk(name)) {
            return null;
        }
        SearchIndexDef def = new SearchIndexDef();
        def.setName(name);
        def.setFields(fieldsOf(name, directory));
        return def;
    }

    @Override
    public boolean createIndex(SearchIndexDef indexDef) {
        if (indexDef == null) {
            throw new IllegalArgumentException("索引定义不能为空");
        }
        String name = requireIndexName(indexDef.getName());
        List<SearchFieldDef> fields = indexDef.getFields() == null ? List.of() : indexDef.getFields();
        validateFields(name, fields);
        engine.ensureIndexDirectory(name);
        if (!fields.isEmpty()) {
            Map<String, String> types = new LinkedHashMap<>();
            for (SearchFieldDef field : fields) {
                types.put(field.getName(), field.getType());
            }
            engine.registerDeclaredFields(name, types);
        }
        return true;
    }

    @Override
    public boolean deleteIndex(String indexName) {
        String name = requireIndexName(indexName);
        boolean existed = engine.removeIndex(name);
        deleteOnDisk(name);
        return existed;
    }

    /**
     * 判断索引存在性（已打开目录或磁盘子目录任一存在即为存在）。
     *
     * @param indexName 索引名，不能为空
     * @return 存在返回 {@code true}
     * @throws IllegalArgumentException 索引名为空或不合法
     */
    public boolean indexExists(String indexName) {
        String name = requireIndexName(indexName);
        return engine.getIndexDirectory(name) != null || onDisk(name);
    }

    @Override
    public Object getClient() {
        return engine;
    }

    /** 已声明字段优先（保留请求顺序与类型），已落盘但未声明的字段追加在后。 */
    private List<SearchFieldDef> fieldsOf(String name, Directory directory) {
        Map<String, SearchFieldDef> merged = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : engine.getDeclaredFields(name).entrySet()) {
            SearchFieldDef field = new SearchFieldDef();
            field.setName(e.getKey());
            field.setType(StringUtils.isBlank(e.getValue()) ? TYPE_TEXT : e.getValue());
            merged.put(e.getKey(), field);
        }
        forEachCommittedField(directory, (fieldName, inferred) -> {
            if (!merged.containsKey(fieldName)) {
                SearchFieldDef field = new SearchFieldDef();
                field.setName(fieldName);
                field.setType(inferred);
                merged.put(fieldName, field);
            }
        });
        List<SearchFieldDef> result = new java.util.ArrayList<>(merged.values());
        return result;
    }

    /** 遍历已落盘索引的字段并回调（字段名, 推断类型）。空索引（无 segments）直接跳过。 */
    private void forEachCommittedField(Directory directory, java.util.function.BiConsumer<String, String> sink) {
        if (directory == null || !engine.hasCommittedSegments(directory)) {
            return;
        }
        try (DirectoryReader reader = DirectoryReader.open(directory)) {
            // FieldInfos 只在叶子读器上可取；跨段需要逐叶子遍历
            for (org.apache.lucene.index.LeafReaderContext leaf : reader.leaves()) {
                org.apache.lucene.index.FieldInfos infos = leaf.reader().getFieldInfos();
                for (FieldInfo info : infos) {
                    sink.accept(info.name, inferType(info));
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("读取 Lucene 索引字段失败", e);
        }
    }

    /** 由 `FieldInfo` 尽力推断字段类型（Lucene 不保存具体类型）。 */
    private static String inferType(FieldInfo info) {
        boolean numeric = info.getPointDimensionCount() > 0
                || info.getDocValuesType() == org.apache.lucene.index.DocValuesType.NUMERIC;
        return numeric ? TYPE_NUMBER : TYPE_TEXT;
    }

    /** 校验请求字段：非空、不重名、不含会改变目录定位的字符。 */
    private static void validateFields(String indexName, List<SearchFieldDef> fields) {
        Set<String> seen = new LinkedHashSet<>();
        for (SearchFieldDef field : fields) {
            if (field == null) {
                throw new IllegalArgumentException("索引字段定义不能为空, 索引名: " + indexName);
            }
            String name = field.getName();
            if (StringUtils.isBlank(name)) {
                throw new IllegalArgumentException("索引字段名不能为空, 索引名: " + indexName);
            }
            if (name.chars().anyMatch(Character::isWhitespace)
                    || name.contains("/") || name.contains("\\") || name.contains("..")) {
                throw new IllegalArgumentException("索引字段名不合法: " + name);
            }
            if (!seen.add(name)) {
                throw new IllegalArgumentException("索引字段名重复: " + name + ", 索引名: " + indexName);
            }
        }
    }

    private boolean onDisk(String name) {
        Path root = engine.getIndexPath();
        return root != null && Files.isDirectory(root.resolve(name));
    }

    /** 物理删除文件索引目录（内存目录由引擎统一释放，这里只处理文件形态）。 */
    private void deleteOnDisk(String name) {
        Path root = engine.getIndexPath();
        if (root == null) {
            return;
        }
        Path dir = root.resolve(name);
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            List<Path> paths = new java.util.ArrayList<>(walk.sorted(Comparator.reverseOrder()).toList());
            for (Path path : paths) {
                Files.deleteIfExists(path);
            }
        } catch (IOException e) {
            throw new IllegalStateException("删除 Lucene 索引目录失败: " + name, e);
        }
    }

    /** 校验并返回索引名。 */
    private static String requireIndexName(String indexName) {
        if (StringUtils.isBlank(indexName)) {
            throw new IllegalArgumentException("索引名不能为空");
        }
        String name = indexName.trim();
        if (name.chars().anyMatch(Character::isWhitespace)
                || name.contains("/") || name.contains("\\") || name.contains("..")) {
            throw new IllegalArgumentException("索引名不合法: " + indexName);
        }
        return name;
    }
}
