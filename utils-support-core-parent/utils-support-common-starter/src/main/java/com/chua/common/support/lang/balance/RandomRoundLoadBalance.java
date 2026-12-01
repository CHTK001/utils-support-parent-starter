package com.chua.common.support.lang.balance;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.spi.annotations.Spi;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import com.chua.common.support.utils.CollectionUtils;


/**
 * 随机轮询负载均衡器。
 * <p>每次选择时对节点列表做随机洗牌后取首节点，提供最朴素的随机分摊效果。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Spi("random")
public class RandomRoundLoadBalance implements LoadBalance {

 /**
  * 节点列表
  */
 private final List<Node> nodes = Wraps.list();

 /**
  * 选择Node
  */
 @Override
 public Node selectNode() {
 if (nodes.isEmpty()) {
 return null;
 }
 // 均匀随机等价于「洗牌取首」，但省去每次 O(n) 洗牌与列表写
 return nodes.get(ThreadLocalRandom.current().nextInt(nodes.size()));
 }

 /**
  * 创建
  */
 @Override
 public LoadBalance create() {
 return new RandomRoundLoadBalance();
 }

 /**
  * Clear
  */
 @Override
 public synchronized LoadBalance clear() {
 nodes.clear();
 return this;
 }

 /**
  * 添加Node
  */
 @Override
 public LoadBalance addNode(Node node) {
 if (node != null) {
 nodes.add(node);
 }
 return this;
 }

 /**
  * 选择
  */
 @Override
 public <T> T select(List<T> values) {
 if (CollectionUtils.isEmpty(values)) {
 return null;
 }
 if (values.size() == 1) {
 return values.getFirst();
 }
 return values.get(ThreadLocalRandom.current().nextInt(values.size()));
 }
}
