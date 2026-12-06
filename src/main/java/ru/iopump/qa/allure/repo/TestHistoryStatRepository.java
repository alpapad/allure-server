package ru.iopump.qa.allure.repo;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import ru.iopump.qa.allure.entity.TestHistoryStatEntity;
import ru.iopump.qa.allure.entity.TestHistoryStatId;

import java.util.List;

@Repository
public interface TestHistoryStatRepository extends JpaRepository<TestHistoryStatEntity, TestHistoryStatId> {

    List<TestHistoryStatEntity> findByIdPath(String path);
}
