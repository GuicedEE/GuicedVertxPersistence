package com.guicedee.persistence.test;

import io.smallrye.mutiny.Uni;
import jakarta.data.Limit;
import jakarta.data.Order;
import jakarta.data.Sort;
import jakarta.data.page.CursoredPage;
import jakarta.data.page.Page;
import jakarta.data.page.PageRequest;
import jakarta.data.repository.Find;
import jakarta.data.repository.Repository;
import java.util.List;
import org.hibernate.reactive.mutiny.Mutiny;

@Repository
public interface ItemRepository {
    Mutiny.StatelessSession session();

    @Find
    Uni<List<RepositoryItem>> limited(Limit limit, Sort<RepositoryItem> sort);

    @Find
    Uni<Page<RepositoryItem>> offset(PageRequest page, Order<RepositoryItem> order);

    @Find
    Uni<CursoredPage<RepositoryItem>> keyed(PageRequest page, Order<RepositoryItem> order);
}
