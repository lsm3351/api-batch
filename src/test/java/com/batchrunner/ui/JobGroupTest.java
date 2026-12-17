package com.batchrunner.ui;

import com.batchrunner.importer.PostmanImporter;
import com.batchrunner.model.AppConfig;
import com.batchrunner.model.BatchJob;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 작업 그룹: 저장/로드, 그룹 목록, Postman 폴더 → 그룹, 그룹 안에서 순서 이동 */
class JobGroupTest {

    private static BatchJob job(String id, String group) {
        BatchJob j = new BatchJob();
        j.setId(id);
        j.setGroup(group);
        return j;
    }

    @Test
    void groupIsSavedAndLoaded() {
        BatchJob j = job("A", "  모바일 ");
        assertEquals("모바일", j.getGroup());                               // 앞뒤 공백 제거
        assertEquals("모바일", BatchJob.fromMap(j.toMap()).getGroup());
        assertEquals("모바일", j.copy().getGroup());
        java.util.Map<String, Object> old = j.toMap();
        old.remove("group");                                               // 예전 설정 파일
        assertEquals("", BatchJob.fromMap(old).getGroup());
    }

    @Test
    void groupNamesAndMembers() {
        AppConfig c = new AppConfig();
        c.getJobs().addAll(Arrays.asList(job("A", "정산"), job("B", ""), job("C", "모바일"), job("D", "정산"), job("E", "모바일")));
        assertEquals(Arrays.asList("정산", "모바일"), c.groupNames());      // 처음 나온 순서
        assertEquals(2, c.jobsInGroup("정산").size());
        assertEquals("D", c.jobsInGroup("정산").get(1).getId());
        assertEquals(1, c.jobsInGroup("").size());                         // 그룹 없음
    }

    @Test
    void postmanFolderBecomesGroup() {
        String json = "{\"info\":{\"name\":\"배치호출\"},\"item\":["
                + "{\"name\":\"모바일\",\"item\":[{\"name\":\"MOB1\",\"request\":{\"method\":\"GET\",\"url\":\"http://h/a\"}}]},"
                + "{\"name\":\"ROOT1\",\"request\":{\"method\":\"GET\",\"url\":\"http://h/b\"}}]}";
        List<BatchJob> jobs = PostmanImporter.importCollection(json).jobs;
        assertEquals("모바일", jobs.get(0).getGroup());
        assertEquals("배치호출", jobs.get(1).getGroup());                   // 폴더 밖 → 컬렉션 이름
    }

    @Test
    void moveOnlyAmongVisibleJobs() {
        BatchJob a = job("A", "G"), x = job("X", ""), b = job("B", "G"), y = job("Y", ""), c = job("C", "G");
        List<BatchJob> all = new ArrayList<>(Arrays.asList(a, x, b, y, c));
        List<BatchJob> visible = Arrays.asList(a, b, c);                   // 그룹 G 를 보고 있음
        JobsPanel.moveWithin(all, visible, Arrays.asList(c), -1);          // C 를 위로
        assertEquals(Arrays.asList(a, x, c, y, b), all);                   // 숨은 X, Y 자리는 그대로
        JobsPanel.moveWithin(all, Arrays.asList(a, c, b), Arrays.asList(a, c), 1);   // 두 개를 함께 아래로
        assertEquals(Arrays.asList(b, x, a, y, c), all);
    }
}
