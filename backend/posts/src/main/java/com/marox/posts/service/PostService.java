package com.marox.posts.service;

import com.marox.posts.dto.PostRequestDto;
import com.marox.posts.dto.PostResponseDto;
import com.marox.posts.dto.UserInteractionDto;
import com.marox.posts.entity.Like;
import com.marox.posts.entity.LikeId;
import com.marox.posts.entity.Post;
import com.marox.posts.enums.PostStatus;
import com.marox.posts.repository.LikeRepository;
import com.marox.posts.repository.PostRepository;
import com.marox.posts.service.client.comments.CommentsFeignClient;
import com.marox.posts.service.client.users.UsersFeignClient;
import com.marox.posts.utilities.FileStorageUtil;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class PostService {

    @Autowired
    private PostRepository postRepository;
    @Autowired
    private LikeRepository likeRepository;
    @Autowired
    private UsersFeignClient usersFeignClient;
    @Autowired
    private CommentsFeignClient commentsFeignClient;
    @Autowired
    private FileStorageUtil fileStorageUtil;
    @Autowired
    private MeterRegistry meterRegistry;

    public Long createPost(PostRequestDto postDto) {
        String savedFileName = fileStorageUtil.uploadFile(postDto.getAuthorId(),postDto.getImageFile());

        Post post = Post.builder()
                .title(postDto.getTitle())
                .content(postDto.getContent())
                .authorId(postDto.getAuthorId())
                .status(postDto.getStatus())
                .imageFileName(savedFileName)
                .build();

        Long postId = postRepository.save(post).getPostId();
        meterRegistry.counter("posts.operations", "operation", "created").increment();

        return postId;
    }

    public List<PostResponseDto> getAllPosts() {
        List<Object[]> results = postRepository.findAllPostsWithLikes();
        return mapResultsToPostDtos(results);
    }

    public PostResponseDto getPostById(Long postId) {
        Post post = postRepository.findById(postId)
                .orElseThrow(() -> new RuntimeException("Post not found"));
        long postLikesCount = likeRepository.countLikesByPostId(postId);
        long commentsCount = Optional.ofNullable(commentsFeignClient.getCommentsCountByPostId(postId).getBody())
                .orElse(0L);

        return mapToPostDto(post,postLikesCount,commentsCount);
    }

    public List<PostResponseDto> getPostsByUserId(Long userId) {
        List<Object[]> results = postRepository.findByAuthorIdWithLikes(userId);
        return mapResultsToPostDtos(results);
    }

    public void updatePost(PostRequestDto postDto) {
        Post post = postRepository.findById(postDto.getPostId())
                .orElseThrow(() -> new RuntimeException("Post not found"));

        // Update post fields
        post.setTitle(postDto.getTitle());
        post.setContent(postDto.getContent());
        post.setAuthorId(postDto.getAuthorId());
        post.setStatus(postDto.getStatus());

        // Delete old image if present
        if (post.getImageFileName() != null) {
            fileStorageUtil.deleteFile(post.getAuthorId(), post.getImageFileName());
        }
        // Upload new image
        String newFileName = fileStorageUtil.uploadFile(postDto.getAuthorId(), postDto.getImageFile());
        post.setImageFileName(newFileName);

        // Save the updated post
        postRepository.save(post);
    }

    public void deletePost(Long postId) {
        Post post = postRepository.findById(postId)
                .orElseThrow(() -> new RuntimeException("Post not found"));

        // Delete image file
        if (post.getImageFileName() != null) {
            fileStorageUtil.deleteFile(post.getAuthorId(), post.getImageFileName());
        }

        postRepository.delete(post);
    }

    public void likePost(Long userId, Long postId) {
        Post post = postRepository.findById(postId)
                .orElseThrow(() -> new RuntimeException("Post not found"));
        // Create the composite key for the Like
        LikeId likeId = LikeId.builder()
                .userId(userId)
                .postId(postId)
                .build();

        Like like = Like.builder()
                .id(likeId)
                .post(post)
                .build();
        // Save the like entity
        likeRepository.save(like);
    }

    @Transactional
    public void unlikePost(Long userId, Long postId) {
        // Create the composite key
        LikeId likeId = LikeId.builder()
                .userId(userId)
                .postId(postId)
                .build();

        // Check existence and delete directly
        if (likeRepository.existsById(likeId)) {
            likeRepository.deleteById(likeId);
        } else {
            throw new RuntimeException("Like entry not found for deletion");
        }
    }

    public List<UserInteractionDto> getPostLikesWithUsersInfo(Long postId) {
        List<Long> userIds = likeRepository.findUserIdsByPostId(postId);
        System.out.println(userIds);
        return Optional.ofNullable(usersFeignClient.getUsersInteractedWithPost(userIds).getBody())
                .orElse(Collections.emptyList());
    }

    public List<PostResponseDto> getUserLikedPosts(Long userId) {
        List<Post> results = likeRepository.findLikedPostsByUserId(userId);

        return results.stream()
                .map(post -> {
                    long postLikesCount = likeRepository.countLikesByPostId(post.getPostId());
                    long commentsCount = Optional.ofNullable(commentsFeignClient.getCommentsCountByPostId(post.getPostId()).getBody())
                            .orElse(0L);

                    return mapToPostDto(post, postLikesCount, commentsCount);
                })
                .toList();
    }

    public boolean isPostLiked(Long userId, Long postId) {
        return likeRepository.existsByUserIdAndPostId(userId, postId);
    }

    public List<PostResponseDto> mapResultsToPostDtos(List<Object[]> results) {
        // 1. Extract post IDs from results
        List<Long> postIds = results.stream()
                .map(result -> (Long) result[2]) // postId is at index 2
                .toList();

        // 2. Fetch comment counts in bulk (single call)
        Map<Long, Long> commentCounts = Optional.ofNullable(commentsFeignClient.getCommentsCountForPosts(postIds).getBody())
                .orElse(Collections.emptyMap());

        // 4. Fetch author info in bulk (single call)
        List<UserInteractionDto> userList = Optional.ofNullable(usersFeignClient.getUsersInfo(List.copyOf(postIds)).getBody())
                .orElse(Collections.emptyList());
        Map<Long, UserInteractionDto> authorInfoMap = userList.stream()
                .collect(Collectors.toMap(
                        UserInteractionDto::getUserId,
                        Function.identity()
                ));

        // 3. Map results to PostDto with functional style
        return results.stream()
                .map(result -> {
                    Long authorId = (Long) result[0];
                    LocalDateTime dateTime = ((Timestamp) result[1]).toLocalDateTime();
                    Long postId = (Long) result[2];
                    String content = (String) result[4];
                    String imageFileName = ((String) result[5]);
                    String title = (String) result[6];
                    PostStatus status = PostStatus.valueOf((String) result[7]);
                    Long likeCount = (Long) result[8];
                    Long commentCount = commentCounts.getOrDefault(postId, 0L);

                    return PostResponseDto.builder()
                            .postId(postId)
                            .title(title)
                            .content(content)
                            .authorInfo(authorInfoMap.get(authorId))
                            .createdAt(dateTime)
                            .status(status)
                            .likesCount(likeCount)
                            .commentsCount(commentCount)
                            .imageFileName(imageFileName)
                            .build();
                })
                .toList();
    }

    // Helper method to convert Post entity to PostDto
    private PostResponseDto mapToPostDto(Post post, long postLikesCount, long commentsCount) {
        UserInteractionDto userInfo = Objects.requireNonNull(usersFeignClient.getUsersInfo(List.of(post.getAuthorId()))
                .getBody()).get(0);

        return PostResponseDto.builder()
                .postId(post.getPostId())
                .title(post.getTitle())
                .content(post.getContent())
                .authorInfo(userInfo)
                .createdAt(post.getCreatedAt())
                .status(post.getStatus())
                .likesCount(postLikesCount)
                .commentsCount(commentsCount)
                .imageFileName(post.getImageFileName())
                .build();
    }

}