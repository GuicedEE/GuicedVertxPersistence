package com.guicedee.persistence.test;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "repository_item")
public class RepositoryItem {
    @Id
    int id;
    int score;
}
