package com.kista.api.finance.domain.model;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

// 13 U6: 두 컨트롤러에 있던 트리 조립을 FinanceCategoryNode.treeOf 하나로 옮겼다. 옮기기 전 조립과 같은 규칙을 고정한다.
class FinanceCategoryNodeTest {

    private static FinanceCategory cat(UUID id, UUID parentId, String name) {
        return new FinanceCategory(id, null, parentId, null, FinanceCategory.Type.EXPENSE, name, 0, null);
    }

    @Test
    void 평면_목록을_임의_depth_트리로_엮고_루트와_형제는_입력_순서를_따른다() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID a1 = UUID.randomUUID();
        UUID a2 = UUID.randomUUID();
        UUID a1x = UUID.randomUUID();
        // 자식이 부모보다 먼저 와도 붙는다
        List<FinanceCategory> flat = List.of(cat(a1x, a1, "a1x"), cat(b, null, "b"), cat(a2, a, "a2"),
                cat(a, null, "a"), cat(a1, a, "a1"));

        List<FinanceCategoryNode> tree = FinanceCategoryNode.treeOf(flat);

        assertThat(tree).extracting(n -> n.category().name()).containsExactly("b", "a");
        assertThat(tree.get(0).children()).isEmpty();
        FinanceCategoryNode nodeA = tree.get(1);
        assertThat(nodeA.children()).extracting(n -> n.category().name()).containsExactly("a2", "a1");
        assertThat(nodeA.children().get(1).children()).extracting(n -> n.category().name()).containsExactly("a1x");
    }

    @Test
    void 부모가_목록에_없는_항목은_트리에_붙지_않는다() {
        UUID root = UUID.randomUUID();
        List<FinanceCategory> flat = List.of(cat(root, null, "root"), cat(UUID.randomUUID(), UUID.randomUUID(), "orphan"));

        List<FinanceCategoryNode> tree = FinanceCategoryNode.treeOf(flat);

        assertThat(tree).hasSize(1);
        assertThat(tree.getFirst().children()).isEmpty();
    }
}
