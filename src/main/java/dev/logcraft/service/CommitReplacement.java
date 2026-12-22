package dev.logcraft.service;

import dev.logcraft.domain.CommitLog;
import dev.logcraft.mapper.CommitMapper;
import dev.logcraft.mapper.WorkItemMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 브랜치에서 사라진 커밋(amend·rebase·squash 병합 뒤 브랜치 삭제)과 그 작업을 정리한다.
 * <ol>
 *   <li>amend·rebase·cherry-pick 은 작성 시각을 그대로 두므로, 같은 커밋의 새 해시를 찾아 작업을 이어 준다</li>
 *   <li>이을 커밋이 없으면(squash 등) 사용자가 손댄 작업은 커밋 기록까지 그대로 둔다. 답·확정·고친 내용은 다시 만들 수 없다</li>
 *   <li>손대지 않은 초안은 예전처럼 비면 지운다. 새 커밋으로 다시 만들어지므로 목록에 겹쳐 남기지 않는다</li>
 * </ol>
 */
@Service
public class CommitReplacement {

    private final CommitMapper commits;
    private final WorkItemMapper items;

    public CommitReplacement(CommitMapper commits, WorkItemMapper items) {
        this.commits = commits;
        this.items = items;
    }

    /** @param superseded 어느 브랜치에서도 닿지 않게 된 커밋. 새 커밋을 먼저 저장한 뒤 부른다 */
    @Transactional
    public void apply(long repoId, Collection<String> superseded) {
        if (superseded.isEmpty()) return;
        List<CommitLog> linked = commits.findLinked(superseded);
        commits.markSuperseded(superseded);
        Set<Long> touched = new LinkedHashSet<>();
        for (CommitLog old : linked) {
            touched.add(old.workItemId);
            CommitLog next = successor(repoId, old, linked);
            if (next != null) {
                commits.assign(List.of(next.hash), old.workItemId);
                commits.unassign(old.hash);
            } else if (!items.hasUserWork(old.workItemId)) {
                commits.unassign(old.hash);
            }
        }
        for (Long id : touched) {
            if (commits.countByWorkItem(id) == 0) items.delete(id);
            else items.recomputePeriod(id);
        }
    }

    /** 같은 커밋의 새 해시 (작성자·작성 시각이 같고 아직 작업이 없는 것). 하나로 정할 수 없으면 null */
    private CommitLog successor(long repoId, CommitLog old, List<CommitLog> linked) {
        List<CommitLog> same = commits.findUnlinkedByAuthorTime(repoId, old.committedAt, old.authorEmail);
        List<CommitLog> sameTitle = same.stream().filter(c -> c.firstLine().equals(old.firstLine())).toList();
        if (sameTitle.size() == 1) return sameTitle.get(0);
        // 메시지를 고친 amend: 그 시각의 커밋이 양쪽에 하나뿐일 때만 같은 커밋으로 본다
        long rivals = linked.stream().filter(c -> c.committedAt.isEqual(old.committedAt)).count();
        return same.size() == 1 && rivals == 1 ? same.get(0) : null;
    }
}
